package it.riri.thermostat.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import it.riri.thermostat.AppContainer
import it.riri.thermostat.R
import it.riri.thermostat.ui.home.HomeScreen
import it.riri.thermostat.ui.home.HomeViewModel
import it.riri.thermostat.ui.schedule.ScheduleScreen
import it.riri.thermostat.ui.schedule.ScheduleViewModel
import it.riri.thermostat.ui.settings.SettingsScreen
import it.riri.thermostat.ui.settings.SettingsViewModel
import it.riri.thermostat.ui.stats.StatsScreen
import it.riri.thermostat.ui.stats.StatsViewModel

private enum class Destination(val route: String, val labelRes: Int, val icon: ImageVector) {
    Home("home", R.string.nav_home, Icons.Filled.Home),
    Schedule("schedule", R.string.nav_schedule, Icons.Filled.CalendarMonth),
    Stats("stats", R.string.nav_stats, Icons.Filled.BarChart),
    Settings("settings", R.string.nav_settings, Icons.Filled.Settings),
}

@Composable
fun RiriRoot(container: AppContainer) {
    val navController = rememberNavController()
    val backStack by navController.currentBackStackEntryAsState()
    val currentRoute = backStack?.destination?.route

    Scaffold(
        bottomBar = {
            NavigationBar {
                Destination.entries.forEach { destination ->
                    NavigationBarItem(
                        selected = currentRoute == destination.route,
                        onClick = {
                            navController.navigate(destination.route) {
                                popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                                launchSingleTop = true
                                restoreState = true
                            }
                        },
                        icon = { Icon(destination.icon, contentDescription = null) },
                        label = { Text(stringResource(destination.labelRes)) },
                    )
                }
            }
        },
    ) { padding ->
        NavHost(
            navController = navController,
            startDestination = Destination.Home.route,
            modifier = Modifier.padding(padding),
        ) {
            composable(Destination.Home.route) {
                val vm: HomeViewModel = viewModel(
                    factory = viewModelFactory { initializer { HomeViewModel(container.repository) } },
                )
                HomeScreen(vm, onOpenSettings = { navController.navigate(Destination.Settings.route) })
            }
            composable(Destination.Schedule.route) {
                val vm: ScheduleViewModel = viewModel(
                    factory = viewModelFactory { initializer { ScheduleViewModel(container.repository) } },
                )
                ScheduleScreen(vm)
            }
            composable(Destination.Stats.route) {
                val vm: StatsViewModel = viewModel(
                    factory = viewModelFactory { initializer { StatsViewModel(container.repository) } },
                )
                StatsScreen(vm)
            }
            composable(Destination.Settings.route) {
                val vm: SettingsViewModel = viewModel(
                    factory = viewModelFactory {
                        initializer { SettingsViewModel(container.settingsStore, container.repository, container.geofenceManager) }
                    },
                )
                SettingsScreen(vm)
            }
        }
    }
}
