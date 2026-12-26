package com.friday.ai.ui.navigation

import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.friday.ai.MainActivity
import com.friday.ai.core.FileAnalyzer
import com.friday.ai.service.capture.ScreenCapture
import com.friday.ai.ui.chat.ChatScreen
import com.friday.ai.ui.chat.ChatViewModel
import com.friday.ai.ui.dashboard.LazuriDashboardScreen
import com.friday.ai.ui.diagnostics.DiagnosticsScreen
import com.friday.ai.ui.settings.SettingsScreen
import org.koin.androidx.compose.koinViewModel
import org.koin.compose.koinInject

@Composable
fun FridayNavGraph(activity: MainActivity) {
    val navController = rememberNavController()

    NavHost(navController = navController, startDestination = "chat") {
        composable("chat") {
            val viewModel: ChatViewModel = koinViewModel()
            // Once, on the first start: everything Android wants allowed, in one place.
            val access: com.friday.ai.ui.access.AccessViewModel = koinViewModel()
            LaunchedEffect(Unit) { if (access.takeFirstRun()) navController.navigate("access") }
            val screenCapture: ScreenCapture = koinInject()
            val fileAnalyzer: FileAnalyzer = koinInject()

            // Consent, denied or given, goes to the view model: it reports a refusal and runs the capture.
            val screenCaptureLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.StartActivityForResult()
            ) { result -> viewModel.onScreenConsent(result.resultCode, result.data) }

            // Only the URI is handled here; the file is read off the main thread by the view model.
            val filePickerLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.StartActivityForResult()
            ) { result ->
                if (result.resultCode == Activity.RESULT_OK) result.data?.data?.let(viewModel::onFilePicked)
            }

            LaunchedEffect(Unit) {
                activity.onWakeWordActivated = {
                    viewModel.onMicClick()
                }
                viewModel.onAnalyzeScreenRequested = {
                    val intent = screenCapture.consentIntent(activity)
                    screenCaptureLauncher.launch(intent)
                }
                viewModel.onAnalyzeFileRequested = {
                    val intent = fileAnalyzer.getFilePickerIntent()
                    filePickerLauncher.launch(intent)
                }
            }

            // A page asked about in the notebook arrives here when the chat comes back.
            val inbox: com.friday.ai.ui.notebook.NotebookInbox = koinInject()
            LaunchedEffect(Unit) { inbox.take()?.let(viewModel::onNotebook) }

            ChatScreen(
                onNavigateToSettings = { navController.navigate("settings") },
                onNavigateToModes = { navController.navigate("modes") },
                onNavigateToNotebook = { navController.navigate("notebook") },
                viewModel = viewModel
            )
        }
        composable("settings") {
            SettingsScreen(
                onNavigateBack = { navController.popBackStack() },
                onOpenDashboard = { navController.navigate("lazuri_dashboard") },
                onOpenDiagnostics = { navController.navigate("diagnostics") },
                onOpenModes = { navController.navigate("modes") },
                onOpenNotes = { navController.navigate("notes") },
                onOpenAccess = { navController.navigate("access") }
            )
        }
        composable("notes") {
            com.friday.ai.ui.notes.NotesScreen(onNavigateBack = { navController.popBackStack() })
        }
        composable("access") {
            com.friday.ai.ui.access.AccessScreen(onNavigateBack = { navController.popBackStack() })
        }
        composable("notebook") {
            com.friday.ai.ui.notebook.NotebookScreen(
                onNavigateBack = { navController.popBackStack() },
                onAsk = { navController.popBackStack() }
            )
        }
        composable("modes") {
            com.friday.ai.ui.modes.ModesScreen(onNavigateBack = { navController.popBackStack() })
        }
        composable("diagnostics") {
            DiagnosticsScreen(
                viewModel = koinViewModel(),
                onNavigateBack = { navController.popBackStack() },
                onOpenSettings = {
                    // Settings is where the screen is opened from; going "back" lands there.
                    if (!navController.popBackStack("settings", inclusive = false)) navController.navigate("settings")
                }
            )
        }
        composable("lazuri_dashboard") {
            LazuriDashboardScreen(onNavigateBack = { navController.popBackStack() })
        }
    }
}
