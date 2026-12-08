package com.scell.moonlight.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.viewmodel.compose.viewModel
import com.scell.moonlight.player.PlayerViewModel

/** The activity-wide PlayerViewModel, so every tab shares one library and one player. */
@Composable
fun activityViewModel(): PlayerViewModel =
    viewModel<PlayerViewModel>(LocalContext.current as ComponentActivity)
