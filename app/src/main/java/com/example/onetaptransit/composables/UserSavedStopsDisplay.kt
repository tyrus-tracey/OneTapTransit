package com.example.onetaptransit.composables

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.onetaptransit.NextArrivalsState
import com.example.onetaptransit.TransitStop
import com.example.onetaptransit.staticdata.VehicleStopTime

/**
 * Displays a list of the user's saved stops.
 * If a stop is queried for its next arrivals, will display next arrival information below that stop.
 */
@Composable
fun UserSavedStopsDisplay(
    savedTransitStopsState: List<TransitStop>,
    nextArrivalsState: State<NextArrivalsState>,
    onStopBannerClick: (String) -> Unit,
    onStopBannerLongClick: (String, String) -> Unit,
    onNextArrivalLongClick: (String, String, String) -> Unit
) {
    Column(modifier = Modifier
        .background(Color.Gray)
        .verticalScroll(rememberScrollState())
    ) {
        for (transitStop in savedTransitStopsState) {
            TransitStopBanner(
                transitStop,
                nextArrivalsState,
                onStopBannerClick,
                onStopBannerLongClick,
                onNextArrivalLongClick
            )
        }
    }
}

/**
 * Displays a stop's stopcode and a short descriptor.
 * Designed to be clicked to query for this stop's next arrivals; the stopcode is passed up to the viewModel.
 * If long-clicked, will pass up stopcode & stopname to create an alert dialog to remove this stop.
 * If a next arrival display is long-clicked, will pass up stopcode, stopname, and headsign to viewModel.
 */
@Composable
fun TransitStopBanner(
    transitStop: TransitStop,
    nextArrivalsState: State<NextArrivalsState>,
    onClick: (String) -> Unit,
    onLongClick: (String, String) -> Unit,
    onNextArrivalLongClick: (String, String, String) -> Unit
) {
    Column(
        modifier = Modifier
            .padding(all = 4.dp)
            .background(Color.LightGray)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(all = 4.dp)
                .combinedClickable(
                    onClick = {
                        onClick(transitStop.stopCode)
                    },
                    onLongClick = {
                        onLongClick(transitStop.stopCode, transitStop.externalStopName)
                    }
                )
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    modifier = Modifier.padding(start = 8.dp, end = 8.dp),
                    text = transitStop.stopCode + " " + transitStop.externalStopName,
                    fontSize = 18.sp,
                    textAlign = TextAlign.Left
                )
                val requestInProgress =
                    nextArrivalsState.value.lastQueriedStopCode == transitStop.stopCode
                Box(
                    modifier = Modifier.height(8.dp)
                ) {
                    if (requestInProgress) {
                        LinearProgressIndicator(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(2.dp),
                            color = Color.Yellow
                        )
                    }
                }
            }
        }


        // If the viewModel state contains this stop's stopcode, retrieve its next arrivals.
        // For each arrival time, create a NextArrivalDisplay composable.

        if (nextArrivalsState.value.nextArrivalsMap.containsKey(transitStop.stopCode)) {
            val nextArrivals =
                nextArrivalsState.value.nextArrivalsMap.getValue(transitStop.stopCode)
            for (nextArrival in nextArrivals) {
                if (!transitStop.ignoreList.contains(nextArrival.tripHeadsign)) {
                    NextArrivalDisplay(
                        nextArrival
                    ) { headsign ->
                        onNextArrivalLongClick(
                            transitStop.stopCode,
                            transitStop.externalStopName,
                            headsign
                        )
                    }
                }
            }
        }
    }
}

/**
 * Displays a single next arrival time, including route and headsign information.
 * Designed to be long-clicked so user can add this headsign to the ignore list.
 */
@Composable
fun NextArrivalDisplay(
    nextArrival: VehicleStopTime,
    onLongClick: (String) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 2.dp, end = 2.dp)
            .height(64.dp)
            .combinedClickable(
                onClick = {},
                onLongClick = {
                    onLongClick(nextArrival.tripHeadsign)
                }
            )
            .background(Color(android.graphics.Color.BLUE)),
        verticalAlignment = Alignment.CenterVertically
    ) {
        val headsignNumber = nextArrival.tripHeadsign.substringBefore(' ')
        val headsignName = nextArrival.tripHeadsign.substringAfter(' ')
        val textColor = Color(android.graphics.Color.rgb(250, 200, 40))

        // Route number
        Text(
            headsignNumber,
            color = textColor,
            modifier = Modifier
                .fillMaxWidth(0.175f)
                .padding(4.dp),
            maxLines = 1,
            autoSize = TextAutoSize.StepBased(24.sp, 32.sp),
            textAlign = TextAlign.End,
        )

        // Headsign
        Text(
            headsignName,
            color = textColor,
            modifier = Modifier
                .fillMaxWidth(0.60f)
                .padding(start = 8.dp, end = 4.dp),
            textAlign = TextAlign.Start,
            fontSize = 18.sp
        )

        // Time
        val arrivalTimeText =
            if (nextArrival.arrivalTime.time == 0L) {
                "--:--:--"
            } else {
                nextArrival.arrivalTime.toString()
            }
        val arrivalTimeTextColor = Color.Yellow
        Text(
            arrivalTimeText,
            color = arrivalTimeTextColor,
            modifier = Modifier
                .fillMaxWidth()
                .padding(end = 8.dp),
            maxLines = 1,
            autoSize = TextAutoSize.StepBased(8.sp, 24.sp),
            textAlign = TextAlign.End,
        )
    }
}