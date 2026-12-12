package com.mikweb.healthchecksync.ui

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.mikweb.healthchecksync.R

class MainActivity : ComponentActivity() {
    private val vm: AppViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        vm.handleLink(intent?.data)
        setContent { HcTheme { Root(vm) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        vm.handleLink(intent.data)
    }
}

@Composable
private fun Root(vm: AppViewModel) {
    val st by vm.state.collectAsState()
    val pending by vm.pendingLink.collectAsState()
    LifecycleResumeEffect(Unit) { vm.refreshSource(); onPauseOrDispose {} }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        when {
            st.paired && pending == null -> MainTabs(vm)
            !st.privacyAccepted -> OnboardingScreen { vm.acceptPrivacy() }
            else -> PairScreen(vm, pending)
        }
    }
    // the link is consumed once the pair screen got it
    LaunchedEffect(pending, st.paired) { if (pending != null && st.paired) vm.consumePendingLink() }
}

@Composable
private fun MainTabs(vm: AppViewModel) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            NavigationBar {
                NavigationBarItem(tab == 0, { tab = 0 }, { Icon(Icons.Filled.Home, null) }, label = { Text(stringResource(R.string.tab_home)) })
                NavigationBarItem(tab == 1, { tab = 1 }, { Icon(Icons.AutoMirrored.Filled.List, null) }, label = { Text(stringResource(R.string.tab_log)) })
                NavigationBarItem(tab == 2, { tab = 2 }, { Icon(Icons.Filled.Settings, null) }, label = { Text(stringResource(R.string.tab_settings)) })
            }
        },
    ) { pad ->
        androidx.compose.foundation.layout.Box(Modifier.padding(pad).consumeWindowInsets(pad)) {
            when (tab) { 0 -> HomeScreen(vm); 1 -> LogScreen(vm); else -> SettingsScreen(vm) }
        }
    }
}
