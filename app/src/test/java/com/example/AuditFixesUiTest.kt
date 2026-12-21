package com.example

import android.app.Application
import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.AppDatabase
import com.example.data.BibleBook
import com.example.data.BibleRepository
import com.example.data.VoiceNote
import com.example.ui.BibleViewModel
import com.example.ui.theme.MyApplicationTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = RobolectricDeviceQualifiers.Pixel8, sdk = [36])
class AuditFixesUiTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var app: Application
    private lateinit var db: AppDatabase
    private lateinit var repository: BibleRepository

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        app.getSharedPreferences("bible_settings", Context.MODE_PRIVATE).edit().clear().commit()
        db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()
        repository = BibleRepository(db.bibleDao())
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun createViewModel(
        fileExistsChecker: (File) -> Boolean = { it.exists() },
        fileDeleter: (File) -> Boolean = { it.delete() }
    ): BibleViewModel {
        return BibleViewModel(
            application = app,
            clock = { System.currentTimeMillis() },
            ioDispatcher = Dispatchers.IO,
            bookJsonLoader = { book: BibleBook ->
                app.assets.open("biblia/${book.fileName}").bufferedReader().use { it.readText() }
            },
            fileExistsChecker = fileExistsChecker,
            fileDeleter = fileDeleter,
            repositoryOverride = repository
        )
    }

    @Test
    fun `audit 04 - clicking search match scrolls directly to target verse in long chapter`() {
        val viewModel = createViewModel()

        composeTestRule.setContent {
            MyApplicationTheme {
                BibleApp(viewModel)
            }
        }

        // Navigate to search from fresh session
        viewModel.navigateTo("buscar")
        composeTestRule.waitForIdle()

        composeTestRule
            .onNodeWithText("Escribe para buscar... (ej. pastor, amor)")
            .performTextInput("Anduve errante como oveja extraviada")

        composeTestRule.waitUntil(timeoutMillis = 10_000) {
            composeTestRule.onAllNodesWithText("SALMOS 119:176").fetchSemanticsNodes().isNotEmpty()
        }

        composeTestRule.onNodeWithText("SALMOS 119:176").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.mainClock.advanceTimeBy(1000)
        composeTestRule.waitForIdle()

        assertEquals("lectura", viewModel.activeScreen)
        assertEquals("Salmos", viewModel.selectedBook.name)
        assertEquals(119, viewModel.selectedChapter)
        assertNull(viewModel.selectedVerse)
        composeTestRule
            .onNodeWithText("anduve errante como oveja extraviada", substring = true, ignoreCase = true)
            .assertIsDisplayed()
    }

    @Test
    fun `audit 02 - completing last day shows Plan completado and allows explicit reset`() {
        val viewModel = createViewModel()
        viewModel.signInWithGoogleEmail("plan-ui@test.com")
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            org.robolectric.shadows.ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
            viewModel.isLoggedIn
        }

        repeat(viewModel.readingPlanPaz.size - 1) {
            viewModel.advancePlan()
        }

        composeTestRule.setContent {
            MyApplicationTheme {
                BibleApp(viewModel)
            }
        }

        // Open day 30 from Home banner
        composeTestRule.onNodeWithTag("home_lazy_column")
            .performScrollToNode(hasTestTag("plan_banner_action_button"))
        composeTestRule.onNodeWithTag("plan_banner_action_button").performClick()
        composeTestRule.waitForIdle()

        assertEquals("lectura", viewModel.activeScreen)
        assertEquals("Salmos", viewModel.selectedBook.name)
        assertEquals(150, viewModel.selectedChapter)

        // Complete Day 30
        composeTestRule.onNodeWithTag("chapter_lazy_column_Salmos_150")
            .performScrollToNode(hasTestTag("complete_plan_day_button"))
        composeTestRule.onNodeWithText("Completar Día 30 de 30 (Final)").performClick()
        composeTestRule.waitForIdle()

        assertEquals("inicio", viewModel.activeScreen)
        assertTrue(viewModel.isPlanCompleted)
        composeTestRule.onNodeWithTag("home_lazy_column")
            .performScrollToNode(hasTestTag("plan_banner_action_button"))
        composeTestRule.onNodeWithText("Plan completado").assertIsDisplayed()
        composeTestRule.onNodeWithText("Reiniciar plan").assertIsDisplayed()

        // Re-open Salmos 150: button should no longer exist
        val salmosBook = com.example.data.BibleData.books.first { it.name == "Salmos" }
        viewModel.selectBookAndChapter(salmosBook, 150)
        composeTestRule.waitForIdle()
        assertTrue(
            composeTestRule.onAllNodesWithText("Completar Día", substring = true)
                .fetchSemanticsNodes().isEmpty()
        )

        // Return to Home and reset plan
        viewModel.navigateTo("inicio")
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("home_lazy_column")
            .performScrollToNode(hasTestTag("plan_banner_action_button"))
        composeTestRule.onNodeWithText("Reiniciar plan").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("home_lazy_column")
            .performScrollToNode(hasText("Día 1: El Señor es mi pastor"))
        composeTestRule.onNodeWithText("Día 1: El Señor es mi pastor").assertIsDisplayed()
    }

    @Test
    fun `audit 05 - failed audio deletion opens retry dialog in UI`() {
        val viewModel = createViewModel(
            fileExistsChecker = { true },
            fileDeleter = { false }
        )

        val note = VoiceNote(id = 1, title = "Audio de prueba", filePath = "/fake/audio.m4a", durationSecs = 10)
        runBlocking { repository.insertVoiceNote(note) }

        composeTestRule.setContent {
            MyApplicationTheme {
                BibleApp(viewModel)
            }
        }

        viewModel.deleteVoiceNote(note)
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule.onAllNodesWithText("No se pudo eliminar el audio").fetchSemanticsNodes().isNotEmpty()
        }

        composeTestRule.onNodeWithText("No se pudo eliminar el audio").assertIsDisplayed()
        composeTestRule.onNodeWithText("Reintentar").assertIsDisplayed()
    }
}
