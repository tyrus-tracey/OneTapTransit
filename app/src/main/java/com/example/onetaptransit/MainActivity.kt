package com.example.onetaptransit

import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Card
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.onetaptransit.composables.GTFSStaticDataImportDisplay
import com.example.onetaptransit.composables.TestButton
import com.example.onetaptransit.composables.TextInputWithTestButton
import com.example.onetaptransit.composables.UserSavedStopsDisplay
import com.example.onetaptransit.notifications.cancelNotification
import com.example.onetaptransit.ui.theme.OneTapTransitTheme
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        setContent {
            OneTapTransitTheme {
                val transitViewModel: TransitViewModel by viewModels()
                val gtfsStaticDataImportState by transitViewModel.gtfsStaticDataImportState.collectAsStateWithLifecycle()
                val transitState = transitViewModel.transitState.collectAsStateWithLifecycle()
                val nextArrivalsState = transitViewModel.nextArrivalsState.collectAsStateWithLifecycle()
                val savedTransitStopsState = transitViewModel.savedTransitStopsState.collectAsStateWithLifecycle()

                if (!transitState.value.userTransitStopsLoaded) {
                    transitViewModel.loadUserSavedTransitStops()
                    transitViewModel.updateUserTransitStopsLoaded(true)
                }

                if (gtfsStaticDataImportState.isLoading) {
                    GTFSStaticDataImportDisplay(
                        gtfsStaticDataImportState,
                        { transitViewModel.cancelStaticDataImport(applicationContext) }
                    )
                }

                Scaffold(
                    modifier = Modifier.imePadding(),
                    bottomBar = {
                        TextInputWithTestButton(
                            transitState,
                            savedTransitStopsState,
                            "Add Stop",
                            "Add Stop",
                            transitViewModel::updateUserEntryStopCode,
                            {
                                transitViewModel.saveTransitStop()
                            },
                            {
                                transitViewModel.updateAddStopState(SimpleWorkState.STANDBY)
                            },
                            false
                        )
                    }
                ) { innerPadding ->
                    Column(
                        modifier = Modifier
                            .padding(innerPadding)
                    ) {
                        var staticDataUpdated by rememberSaveable { mutableStateOf(false) }
                        var realtimeUpdated by rememberSaveable { mutableStateOf(false) }
                        var tablesTruncated by rememberSaveable { mutableStateOf(false) }

                        Row() {
                            TestButton(
                                "Static Data",
                                "Static Data Downloaded",
                                {
                                    transitViewModel.updateStaticData(this@MainActivity) {
                                        staticDataUpdated = true
                                        cancelNotification(999, applicationContext)
                                    }
                                },
                                staticDataUpdated,
                                false,
                                false,
                                {}
                            )

                            TestButton(
                                "Realtime",
                                "Realtime Downloaded",
                                {
                                    transitViewModel.updateRealtimeFeed(this@MainActivity) {
                                        realtimeUpdated = true
                                    }
                                },
                                realtimeUpdated,
                                false,
                                false,
                                {}
                            )

                            TestButton(
                                "Truncate Stops",
                                "Truncate Stops",
                                onButtonClick = {
                                    transitViewModel.truncateAllTables() {
                                        tablesTruncated = true
                                    }
                                },
                                false,
                                tablesTruncated,
                                false,
                                {
                                    tablesTruncated = false
                                }
                            )
                        }

                        UserSavedStopsDisplay(
                            savedTransitStopsState.value.userSavedTransitStops,
                            nextArrivalsState,
                            onStopBannerClick = { stopCode ->
                                transitViewModel.queryNextArrival(
                                    stopCode,
                                    onQueryResponse = {}
                                )
                            },
                            onStopBannerLongClick = { stopCode, stopName ->
                                transitViewModel.updateLongClickedTransitStop(stopCode, stopName)
                                transitViewModel.updateShowRemoveStopAlertDialog(true)
                            },
                            onNextArrivalLongClick = { stopCode, stopName, headsign ->
                                transitViewModel.updateLongClickedTransitStop(stopCode, stopName)
                                transitViewModel.updateLongClickedHeadsign(headsign)
                                transitViewModel.updateShowIgnoreHeadsignDialog(true)
                            }
                        )

                        if (savedTransitStopsState.value.showRemoveStopDialog) {
                            val stopCode = savedTransitStopsState.value.longClickedStopCode
                            val stopName = savedTransitStopsState.value.longClickedStopName
                            if (stopCode == null || stopName == null) {
                                Log.e("MAIN ACTIVITY", "Attempted to create Remove Stop Dialog, but selected transitStop state value is null: stopCode: $stopCode, stopName: $stopName")
                            } else {
                                Dialog(
                                    onDismissRequest = { transitViewModel.updateShowRemoveStopAlertDialog(false) }
                                ){
                                    Card(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(375.dp)
                                            .padding(16.dp),
                                        shape = RoundedCornerShape(16.dp)
                                    ) {
                                        Column(
                                            modifier = Modifier
                                                .fillMaxSize(),
                                            verticalArrangement = Arrangement.Center,
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                        ) {
                                            Text(
                                                text = "$stopCode $stopName",
                                                fontSize = 16.sp,
                                                textAlign = TextAlign.Center
                                            )
                                            TextButton(onClick = {
                                                transitViewModel.updateShowStopRenameDialog(true)
                                            }) {
                                                Text(text="Rename")
                                            }
                                            TextButton(onClick = {
                                                transitViewModel.clearIgnoreListForTransitStop(stopCode)
                                                transitViewModel.updateShowRemoveStopAlertDialog(false)
                                            }) {
                                                Text(text="Reset Ignore List")
                                            }
                                            TextButton(onClick = {
                                                transitViewModel.removeTransitStopByStopCode(stopCode)
                                                transitViewModel.updateShowRemoveStopAlertDialog(false)
                                            }) {
                                                Text(text="Remove Stop")
                                            }
                                            TextButton(onClick = {
                                                transitViewModel.updateShowRemoveStopAlertDialog(false)
                                            }) {
                                                Text(text="Cancel")
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        if (savedTransitStopsState.value.showStopRenameDialog) {
                            transitViewModel.updateShowRemoveStopAlertDialog(false)
                            Dialog(onDismissRequest = { transitViewModel.updateShowStopRenameDialog(false) }) {
                                val stopcode = savedTransitStopsState.value.longClickedStopCode ?: ""
                                val focusmngr = LocalFocusManager.current

                                TextField(
                                    value = savedTransitStopsState.value.userEntryNewStopName,
                                    onValueChange = { transitViewModel.updateUserEntryNewStopName(it) },
                                    label = { Text("Enter new stop name: ")},
                                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                                    keyboardActions = KeyboardActions(
                                        onDone = {
                                            focusmngr.clearFocus()
                                            transitViewModel.updateShowStopRenameDialog(false)
                                            transitViewModel.renameExternalStopName(stopcode)
                                        }
                                    )
                                )

                            }
                        }

                        if (savedTransitStopsState.value.showIgnoreHeadsignDialog) {
                            Dialog(
                                onDismissRequest = { transitViewModel.updateShowIgnoreHeadsignDialog(false) }
                            ) {
                                val stopCode = savedTransitStopsState.value.longClickedStopCode
                                val stopName = savedTransitStopsState.value.longClickedStopName
                                val headsign = savedTransitStopsState.value.longClickedHeadsign
                                if (stopCode == null || stopName == null || headsign == null) {
                                    Log.e("MAIN ACTIVITY", "Attempted to create Ignore Headsign Dialog, but selected transitStop state value is null: stopCode: $stopCode, stopName: $stopName, headsign: $headsign")
                                } else {

                                    Card(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(375.dp)
                                            .padding(16.dp),
                                        shape = RoundedCornerShape(16.dp)
                                    ) {
                                        Column(
                                            modifier = Modifier
                                                .fillMaxSize(),
                                            verticalArrangement = Arrangement.Center,
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                        ) {
                                            Text(
                                                text = "$stopCode $stopName",
                                                fontSize = 16.sp,
                                                textAlign = TextAlign.Center
                                            )
                                            TextButton(onClick = {
                                                transitViewModel.addHeadsignToIgnoreListForTransitStop(stopCode, headsign)
                                                transitViewModel.updateShowIgnoreHeadsignDialog(false)
                                            }) {
                                                Text(text = "Ignore updates for $headsign")
                                            }
                                            TextButton(onClick = {
                                                transitViewModel.updateShowIgnoreHeadsignDialog(
                                                    false
                                                )
                                            }) {
                                                Text(text = "Cancel")
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}