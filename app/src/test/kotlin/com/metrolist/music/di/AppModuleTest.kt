package com.metrolist.music.di

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import org.junit.Test
import org.koin.core.annotation.KoinExperimentalAPI
import org.koin.test.verify.verify

class AppModuleTest {
    /** Fails when a constructor needs something no definition provides; Koin would only report that at runtime. */
    @OptIn(KoinExperimentalAPI::class)
    @Test
    fun everyDefinitionCanBeResolved() {
        appModule.verify(extraTypes = listOf(Context::class, SavedStateHandle::class))
    }
}
