package com.nos.ridedaemon.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import com.nos.ridedaemon.core.qr.QrContent
import com.nos.ridedaemon.feature.ap.QrScanScreen
import com.nos.ridedaemon.feature.hud.HudDebugScreen
import com.nos.ridedaemon.feature.hud.HudScreen
import com.nos.ridedaemon.feature.login.LoginScreen

@Composable
fun AppNavGraph(
    navController: NavHostController,
    startDestination: String = AppDestination.Hud.route
) {
    NavHost(
        navController = navController,
        startDestination = startDestination
    ) {
        composable(AppDestination.Hud.route) { backStackEntry ->
            val qrResultState = backStackEntry
                .savedStateHandle
                .getStateFlow<QrContent?>("qrResult", QrContent.Unknown)
                .collectAsState()

            HudScreen(
                hudQrValue = qrResultState.value,
                onShowQrScanner = {
                    navController.navigate(AppDestination.QrScan.route)
                },
                onShowDebug = {
                    navController.navigate(AppDestination.Debug.route)
                }
            )
        }

        composable(AppDestination.Debug.route) {
            HudDebugScreen(
                onBack = { navController.popBackStack() }
            )
        }

        composable(AppDestination.QrScan.route) {
            QrScanScreen(
                onQrScanned = { qrValue ->
                    navController.previousBackStackEntry?.savedStateHandle?.set("qrResult", qrValue)
                    navController.popBackStack()
                },
                onBack = {
                    navController.popBackStack()
                }
            )
        }

        composable(AppDestination.Login.route) {
            LoginScreen(
                onLoginSuccess = {
                    navController.navigate(AppDestination.Hud.route) {
                        popUpTo(AppDestination.Login.route) { inclusive = true }
                    }
                }
            )
        }
    }
}
