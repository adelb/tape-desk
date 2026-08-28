package com.tape.desk.ui.nav

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CandlestickChart
import androidx.compose.material.icons.outlined.MenuBook
import androidx.compose.material.icons.outlined.Radar
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.tape.desk.service.DeskService
import com.tape.desk.ui.screens.DeskScreen
import com.tape.desk.ui.screens.JournalScreen
import com.tape.desk.ui.screens.ScanScreen
import com.tape.desk.ui.screens.SetupScreen
import com.tape.desk.ui.screens.SetupViewModel
import com.tape.desk.ui.screens.SymbolScreen
import com.tape.desk.ui.theme.Carbon
import com.tape.desk.ui.theme.TapeType

sealed class Dest(val route: String, val label: String, val icon: ImageVector) {
    data object Desk : Dest("desk", "Desk", Icons.Outlined.CandlestickChart)
    data object Scan : Dest("scan", "Scan", Icons.Outlined.Radar)
    data object Journal : Dest("journal", "Journal", Icons.Outlined.MenuBook)
    data object Setup : Dest("setup", "Setup", Icons.Outlined.Tune)

    companion object {
        val tabs: List<Dest> by lazy { listOf(Desk, Scan, Journal, Setup) }
        const val SYMBOL = "symbol/{symbol}"
        fun symbol(s: String) = "symbol/$s"
    }
}

@Composable
fun TapeNav(openSymbol: String?, onSymbolConsumed: () -> Unit, onKeepScreenOn: (Boolean) -> Unit) {
    val nav = rememberNavController()
    val setupVm: SetupViewModel = viewModel()
    val prefs by setupVm.prefs.collectAsStateWithLifecycle()
    val context = LocalContext.current
    LaunchedEffect(prefs.keepScreenOn) { onKeepScreenOn(prefs.keepScreenOn) }
    // A force-stop or reboot kills the poller; the switch stays on, so bring it back on launch.
    LaunchedEffect(prefs.liveDesk) { if (prefs.liveDesk) DeskService.start(context) }
    LaunchedEffect(openSymbol) {
        if (openSymbol != null) {
            nav.navigate(Dest.symbol(openSymbol)) { launchSingleTop = true }
            onSymbolConsumed()
        }
    }

    Column(Modifier.fillMaxSize().background(Carbon.background).statusBarsPadding().navigationBarsPadding()) {
        Box(Modifier.weight(1f)) {
            NavHost(nav, startDestination = Dest.Desk.route) {
                composable(Dest.Desk.route) { DeskScreen(onOpen = { nav.navigate(Dest.symbol(it)) }) }
                composable(Dest.Scan.route) { ScanScreen(onOpen = { nav.navigate(Dest.symbol(it)) }) }
                composable(Dest.Journal.route) { JournalScreen() }
                composable(Dest.Setup.route) { SetupScreen(setupVm) }
                composable(Dest.SYMBOL) { entry ->
                    val symbol = entry.arguments?.getString("symbol") ?: return@composable
                    SymbolScreen(symbol = symbol, onBack = { nav.popBackStack() })
                }
            }
        }
        BottomBar(nav)
    }
}

@Composable
private fun BottomBar(nav: NavHostController) {
    val backStack by nav.currentBackStackEntryAsState()
    val current = backStack?.destination
    Column(Modifier.fillMaxWidth().background(Carbon.layer01)) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(Carbon.borderSubtle01))
        Row(Modifier.fillMaxWidth().height(56.dp)) {
            Dest.tabs.forEach { d ->
                val selected = current?.hierarchy?.any { it.route == d.route } == true
                Column(
                    Modifier
                        .weight(1f)
                        .fillMaxSize()
                        .clickable {
                            nav.navigate(d.route) {
                                popUpTo(nav.graph.findStartDestination().id) { saveState = true }
                                launchSingleTop = true
                                restoreState = true
                            }
                        },
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Box(Modifier.fillMaxWidth().height(2.dp).background(if (selected) Carbon.interactive else Carbon.layer01))
                    Spacer(Modifier.height(8.dp))
                    Icon(d.icon, contentDescription = d.label, tint = if (selected) Carbon.textPrimary else Carbon.textHelper, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.height(4.dp))
                    Text(d.label, style = TapeType.label01, color = if (selected) Carbon.textPrimary else Carbon.textHelper)
                }
            }
        }
    }
}
