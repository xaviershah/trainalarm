package com.trainalarm.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.trainalarm.app.ui.RootScreen

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val environment = AppEnvironment.get(this, intent.getStringExtra("scenario"), intent.getIntExtra("demoSpeed", 1).coerceAtLeast(1).toDouble(),
            // Debug only, like the iOS -trainalarm-proxy-url: adb shell am start -n ... --es trainalarm_proxy_url http://10.0.2.2:8787/v1
            proxyUrlExtra = if (BuildConfig.DEBUG) intent.getStringExtra("trainalarm_proxy_url") else null)
        environment.prompter.delegate = ActivityPermissionPrompter(this)
        environment.resumeJourneyIfReal()   // real mode only; needs no prompter, so a null delegate is fine
        setContent { RootScreen(environment) }
    }

    override fun onDestroy() {
        // The environment outlives the Activity; do not keep a destroyed Activity alive.
        if (isFinishing) AppEnvironment.get(this, null).prompter.delegate = null
        super.onDestroy()
    }
}
