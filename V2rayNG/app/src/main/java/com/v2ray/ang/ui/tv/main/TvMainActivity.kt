package com.v2ray.ang.ui.tv.main

import android.os.Bundle
import androidx.compose.runtime.Composable
import com.v2ray.ang.ui.mobile.base.HelperBaseComponentActivity

class TvMainActivity : HelperBaseComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        finishAndRemoveTask()
    }

    @Composable
    override fun ScreenContent() {
    }
}