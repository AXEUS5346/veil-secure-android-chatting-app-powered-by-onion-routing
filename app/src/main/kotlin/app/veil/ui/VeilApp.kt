package app.veil.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.IntOffset
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.veil.ui.feature.AddContactScreen
import app.veil.ui.feature.ChatScreen
import app.veil.ui.feature.ContactsScreen
import app.veil.ui.feature.HomeScreen
import app.veil.ui.feature.ImportInviteScreen
import app.veil.ui.feature.InviteScreen
import app.veil.ui.feature.NewGroupScreen
import app.veil.ui.feature.OnboardingScreen
import app.veil.ui.feature.SettingsScreen
import app.veil.ui.feature.VerifyContactScreen
import app.veil.ui.theme.Motion
import app.veil.ui.theme.VeilTheme

@Composable
fun VeilApp(viewModel: ChatViewModel) {
    val identity by viewModel.identity.collectAsStateWithLifecycle()
    val navigation by viewModel.navigation.collectAsStateWithLifecycle()
    val appearance by viewModel.appearanceFlow.collectAsStateWithLifecycle()
    val message by viewModel.message.collectAsStateWithLifecycle()
    val incoming by viewModel.incomingInvite.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }

    LaunchedEffect(message) {
        message?.let {
            snackbar.showSnackbar(it)
            viewModel.consumeMessage()
        }
    }

    // Fires once an identity exists, including right after onboarding creates one.
    LaunchedEffect(identity != null) {
        if (identity != null) viewModel.autoConnectOnLaunch()
    }

    // An invite arriving from another app opens its own confirmation step once an identity exists.
    LaunchedEffect(incoming != null, identity != null) {
        if (incoming != null && identity != null) viewModel.navigate(Screen.ImportInvite)
    }

    BackHandler(enabled = identity != null && navigation.stack.size > 1) {
        viewModel.goBack()
    }

    VeilTheme(appearance = appearance) {
        Scaffold(snackbarHost = { SnackbarHost(snackbar) }) { padding ->
            Box(Modifier.fillMaxSize().padding(padding)) {
                if (identity == null) {
                    OnboardingScreen(viewModel)
                } else {
                    AnimatedContent(
                        targetState = navigation.current,
                        modifier = Modifier.fillMaxSize(),
                        label = "screen",
                        transitionSpec = {
                            // Messages' shared-axis move: 450 ms of emphasized spatial travel with a
                            // quarter-width offset, a fast fade-out, and a delayed gentle fade-in so
                            // the incoming screen resolves after it has begun moving.
                            val spatial = tween<IntOffset>(Motion.Long1, easing = Motion.Emphasized)
                            val shift = if (navigation.forward) 1 else -1
                            (
                                slideInHorizontally(spatial) { width -> width * shift / 4 } +
                                    fadeIn(
                                        tween(
                                            durationMillis = Motion.Medium3,
                                            delayMillis = Motion.Short2,
                                            easing = Motion.StandardDecelerate
                                        )
                                    )
                                ) togetherWith (
                                slideOutHorizontally(spatial) { width -> -width * shift / 4 } +
                                    fadeOut(
                                        tween(
                                            durationMillis = Motion.Short2,
                                            easing = Motion.StandardAccelerate
                                        )
                                    )
                                )
                        }
                    ) { screen ->
                        ScreenContent(screen, viewModel)
                    }
                }
            }
        }
    }
}

@Composable
private fun ScreenContent(screen: Screen, viewModel: ChatViewModel) {
    Box(Modifier.fillMaxSize()) {
        when (screen) {
            Screen.Home -> HomeScreen(viewModel)
            Screen.Contacts -> ContactsScreen(viewModel)
            Screen.Invite -> InviteScreen(viewModel)
            Screen.AddContact -> AddContactScreen(viewModel)
            Screen.NewGroup -> NewGroupScreen(viewModel)
            Screen.ImportInvite -> ImportInviteScreen(viewModel)
            is Screen.Settings -> SettingsScreen(screen.section, viewModel)
            is Screen.Chat -> ChatScreen(screen.conversationId, viewModel)
            is Screen.VerifyContact -> VerifyContactScreen(screen.contactId, viewModel)
        }
    }
}
