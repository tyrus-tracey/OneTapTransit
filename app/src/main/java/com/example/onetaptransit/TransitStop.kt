package com.example.onetaptransit

import com.example.onetaptransit.staticdata.UserSavedTransitStop

/**
 * Bundles stop information directly relevant to the user.
 * internalStopName: The stop name as written in stops.txt.
 * externalStopName: What is displayed in the UI, user-modifiable.
 * ignoreList: Trip headsigns the user does not want next arrival info for.
 */
data class TransitStop(
    val stopCode: String,
    val internalStopName: String,
    val externalStopName: String = internalStopName,
    val ignoreList: Set<String> = emptySet()
)

fun userSavedTransitStopToTransitStop(userSavedTransitStop: UserSavedTransitStop) : TransitStop {
    return TransitStop(
        userSavedTransitStop.stopCode,
        userSavedTransitStop.internalStopName,
        userSavedTransitStop.externalStopName,
        userSavedTransitStop.ignoreList.split(',').toSet()
    )
}

fun transitStopToUserSavedTransitStop(transitStop: TransitStop) : UserSavedTransitStop {
    return UserSavedTransitStop(
        transitStop.stopCode,
        transitStop.internalStopName,
        transitStop.externalStopName,
        transitStop.ignoreList.joinToString(",")
    )
}