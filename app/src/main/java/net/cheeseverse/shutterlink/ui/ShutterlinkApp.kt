package net.cheeseverse.shutterlink.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.compose.viewModel
import net.cheeseverse.shutterlink.AppContainer
import net.cheeseverse.shutterlink.ShutterlinkApplication
import net.cheeseverse.shutterlink.ui.screens.GalleryScreen
import net.cheeseverse.shutterlink.ui.screens.HomeScreen
import net.cheeseverse.shutterlink.ui.screens.SettingsScreen
import net.cheeseverse.shutterlink.ui.viewmodels.GalleryViewModel
import net.cheeseverse.shutterlink.ui.viewmodels.HomeViewModel
import net.cheeseverse.shutterlink.ui.viewmodels.SettingsViewModel

private enum class AppDestination(val label: String, val icon: ImageVector) {
    HOME("Home", Icons.Default.Home),
    GALLERY("Gallery", Icons.Default.List),
    SETTINGS("Settings", Icons.Default.Settings),
}

private fun <VM : ViewModel> vmFactory(create: () -> VM): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T = create() as T
}

@Composable
fun ShutterlinkApp(container: AppContainer) {
    val application = LocalContext.current.applicationContext as ShutterlinkApplication
    val homeVm: HomeViewModel = viewModel(factory = vmFactory { HomeViewModel(application, container) })
    val galleryVm: GalleryViewModel = viewModel(factory = vmFactory { GalleryViewModel(application, container) })
    val settingsVm: SettingsViewModel = viewModel(factory = vmFactory { SettingsViewModel(application, container) })

    var destinationName by rememberSaveable { mutableStateOf(AppDestination.HOME.name) }
    val destination = AppDestination.valueOf(destinationName)
    fun navigate(target: AppDestination) {
        destinationName = target.name
    }

    BackHandler(enabled = destination != AppDestination.HOME) {
        navigate(AppDestination.HOME)
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= 600.dp
        Scaffold(
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            bottomBar = {
                if (!wide) {
                    NavigationBar {
                        AppDestination.entries.forEach { item ->
                            NavigationBarItem(
                                selected = destination == item,
                                onClick = { navigate(item) },
                                icon = { Icon(item.icon, contentDescription = item.label) },
                                label = { Text(item.label) },
                            )
                        }
                    }
                }
            },
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .consumeWindowInsets(innerPadding),
            ) {
                if (wide) {
                    NavigationRail(modifier = Modifier.fillMaxHeight()) {
                        AppDestination.entries.forEach { item ->
                            NavigationRailItem(
                                selected = destination == item,
                                onClick = { navigate(item) },
                                icon = { Icon(item.icon, contentDescription = item.label) },
                                label = { Text(item.label) },
                            )
                        }
                    }
                }
                Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                    when (destination) {
                        AppDestination.HOME -> HomeScreen(
                            vm = homeVm,
                            onOpenGallery = { navigate(AppDestination.GALLERY) },
                            onOpenSettings = { navigate(AppDestination.SETTINGS) },
                        )
                        AppDestination.GALLERY -> GalleryScreen(
                            vm = galleryVm,
                            onOpenHome = { navigate(AppDestination.HOME) },
                            onOpenSettings = { navigate(AppDestination.SETTINGS) },
                        )
                        AppDestination.SETTINGS -> SettingsScreen(vm = settingsVm)
                    }
                }
            }
        }
    }
}
