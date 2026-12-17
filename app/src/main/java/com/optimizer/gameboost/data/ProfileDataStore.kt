package com.optimizer.gameboost.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStore

val Context.profileDataStore: DataStore<Preferences> by preferencesDataStore(name = "gameboost_profile")
