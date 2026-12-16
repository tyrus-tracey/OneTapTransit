package com.example.onetaptransit

import android.content.Context
import android.util.Log
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.asFlow
import androidx.lifecycle.viewModelScope
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.example.onetaptransit.consts.KEY_STATIC_TABLE_NAME
import com.example.onetaptransit.consts.REALTIME_PB_FILENAME
import com.example.onetaptransit.consts.STATIC_DATA_IMPORT_UNIQUE_WORK_NAME
import com.example.onetaptransit.consts.STATIC_DATA_TABLE_IMPORTER_TAG
import com.example.onetaptransit.consts.WORKER_PROGRESS
import com.example.onetaptransit.notifications.cancelNotification
import com.example.onetaptransit.notifications.launchNotification
import com.example.onetaptransit.staticdata.StaticDataRepository
import com.example.onetaptransit.staticdata.VehicleStopTime
import com.example.onetaptransit.workers.RealtimeFeedFetcher
import com.example.onetaptransit.workers.StaticDataFetcher
import com.example.onetaptransit.workers.StaticDataTableImporter
import com.example.onetaptransit.workers.StaticDataTableName
import com.google.transit.realtime.GtfsRealtime.FeedMessage
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import javax.inject.Inject


@HiltViewModel
class TransitViewModel @Inject constructor(
    private val repo: StaticDataRepository
) : ViewModel() {
    private val _transitState = MutableStateFlow(TransitState())
    private val _gtfsStaticDataImportState = MutableStateFlow(GTFSStaticDataImportProgressState())
    private val _nextArrivalsState = MutableStateFlow(NextArrivalsState())
    private val _savedTransitStopsState = MutableStateFlow(SavedTransitStopsState())
    val transitState = _transitState.asStateFlow()
    val gtfsStaticDataImportState = _gtfsStaticDataImportState.asStateFlow()
    val nextArrivalsState = _nextArrivalsState.asStateFlow()
    val savedTransitStopsState = _savedTransitStopsState.asStateFlow()

    /**
     * Fetch feed from Translink API.
     * Upon completion, dump feed to Log.
     */
    fun updateRealtimeFeed(context: Context, onProcessComplete: () -> Unit) {
        val uniqueWorkName = "UPDATE_REALTIME_FEED"
        viewModelScope.launch {
            val realtimeFeedFetcher = OneTimeWorkRequestBuilder<RealtimeFeedFetcher>().build()
            WorkManager.getInstance(context).beginUniqueWork(
                uniqueWorkName,
                ExistingWorkPolicy.KEEP,
                realtimeFeedFetcher
            ).enqueue()


            // Create listener for when work is complete.
            WorkManager.getInstance(context).getWorkInfosForUniqueWorkLiveData(uniqueWorkName).asFlow()
                .collect { workInfo ->
                    val workState = workInfo.first().state
                    if (workState == WorkInfo.State.SUCCEEDED) {
                        val realtimeFeedFile = File(context.cacheDir, REALTIME_PB_FILENAME)
                        val updatedFeed = FeedMessage.parseFrom(realtimeFeedFile.readBytes())

                        _transitState.update {
                            it.copy(realtimeFeed = updatedFeed)
                        }

                        val entityList = transitState.value.realtimeFeed.entityList
                        for (entity in entityList) {
                            if (entity.hasTripUpdate()) {
                                Log.d("REALTIME ENTITY", entity.getTripUpdate().toString())
                            }
                        }
                        onProcessComplete()
                    }
                }
        }
    }

    /**
     * Fetch static data from Translink API and import tables to DB.
     * Upon completion, call onProcessComplete().
     */
    // Store scoped job so that process can be canceled, as calling WorkManager.cancelWork
    //  won't stop the process the listeners are set up in.
    private var importProgressObserver: Job? = null
    fun updateStaticData(context: Context, onProcessComplete: () -> Unit) {
        importProgressObserver?.cancel()
        importProgressObserver = viewModelScope.launch {
            updateIsLoading(true)
            val dataFetcher = OneTimeWorkRequestBuilder<StaticDataFetcher>()
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .build()

            val tableImporters = mutableListOf<OneTimeWorkRequest>()

            // Create list of import workers
            // Using setExpedited() seems to persist better in background
            // Importer tag + table name tags used to later identify these workers
            for (table in StaticDataTableName.entries) {
                val tableImporter = OneTimeWorkRequestBuilder<StaticDataTableImporter>()
                    .setInputData(
                        workDataOf(
                            KEY_STATIC_TABLE_NAME to table.name
                        )
                    )
                    .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                    .addTag(STATIC_DATA_TABLE_IMPORTER_TAG)
                    .addTag(table.name)
                    .build()
                tableImporters.addLast(tableImporter)
            }

            // Start work chain of fetcher, then importers
            WorkManager.getInstance(context).beginUniqueWork(
                STATIC_DATA_IMPORT_UNIQUE_WORK_NAME,
                ExistingWorkPolicy.KEEP,
                dataFetcher
            )
                .then(tableImporters)
                .enqueue()

            launchNotification(
                999,
                "Importing GTFS Static Data",
                "Tap to view more.",
                "",
                context
            )

            // Create listeners for work progress and completion state changes.
            WorkManager.getInstance(context).getWorkInfosForUniqueWorkLiveData(STATIC_DATA_IMPORT_UNIQUE_WORK_NAME)
                .asFlow()
                .collect { workInfos ->
                    // For each importer, listen to progress changes and update ViewModel
                    val tableImporterInfos = workInfos.filter { it.tags.contains(STATIC_DATA_TABLE_IMPORTER_TAG) }

                    for (tableImporterInfo in tableImporterInfos) {
                        val tableTag = tableImporterInfo.tags.first { tag ->
                            StaticDataTableName.entries.any { it.name == tag }
                        }

                        val table = StaticDataTableName.fromString(tableTag)
                        val importProgress = tableImporterInfo.progress.getInt(WORKER_PROGRESS, 0)

                        if (tableImporterInfo.state == WorkInfo.State.RUNNING) {
                            updateImportProgress(table, importProgress, true)
                        }
                    }

                    if (workInfos.all { it.state == WorkInfo.State.SUCCEEDED } ) {
                        updateIsLoading(false)
                        onProcessComplete()
                        cancelNotification(999, context)
                    }
                }
        }
    }

    /**
     * Given a stopcode, query for the next scheduled arrivals.
     * Caller is responsible for validating stopcode before querying.
     */
    fun queryNextArrival(
        stopCode: String,
        onQueryResponse: () -> Unit
    ) {
        viewModelScope.launch {
            updateLastQueriedStopCode(stopCode)
            runCatching {
                repo.getNextScheduledArrival(stopCode, true)
            }.onSuccess {
                updateNextArrivals(stopCode, it)
                setQuerySuccessState(true)
            }.onFailure {
                setQueryFailedState(true)
            }
            updateLastQueriedStopCode(null)
            onQueryResponse()
        }
    }

    fun truncateAllTables(onProcessComplete: () -> Unit) {
        viewModelScope.launch {
            repo.truncateAllTables()
            onProcessComplete()
        }
    }

    /**
     * Resets static import state and cancels import worker chain.
     * NOTE: Calls pruneWork() to ensure work stops, but may cause unintended results. May require a work-around.
     */
    fun cancelStaticDataImport(context: Context) {
        resetStaticImportState()
        WorkManager.getInstance(context).cancelUniqueWork(STATIC_DATA_IMPORT_UNIQUE_WORK_NAME)
        importProgressObserver?.cancel()
        WorkManager.getInstance(context).pruneWork()
    }

    fun updateUserEntryStopCode(newStopCode: String) {
        _transitState.update { it.copy(userEntryStopCode = newStopCode) }
    }

    fun updateUserTransitStopsLoaded(newState: Boolean) {
        _transitState.update { it.copy(userTransitStopsLoaded = newState) }
    }

    fun updateAddStopState(newState: SimpleWorkState) {
        _savedTransitStopsState.update { it.copy(addNewStopWorkState = newState) }
    }

    /**
     * Reads the currently entered stop code value, validates stop code, then adds a new TransitStop
     * to _savedTransitStopsState.userSavedTransitStops.
     * Has side effect of modifying _savedTransitStopsState.addNewStopWorkState:
     *  At start of function                -> IN_PROGRESS
     *  If validation fails                 -> FAILED
     *  If trying to save a duplicate stop  -> FAILED
     *  Successfully saved a new stop       -> SUCCESS
     * Caller is responsible for setting it back to STANDBY after handling work state result.
     */
    fun saveTransitStop() {
        val userEntryStopCode = transitState.value.userEntryStopCode

        viewModelScope.launch {
            updateAddStopState(SimpleWorkState.IN_PROGRESS)
            if (!repo.validateStopCode(userEntryStopCode)) {
                updateAddStopState(SimpleWorkState.FAILED)
                Log.d("TRACE", "Invalid stop code.")
                return@launch
            }

            val userSavedStopCodes = savedTransitStopsState.value.userSavedTransitStops.map { stop -> stop.stopCode }
            if (userSavedStopCodes.contains(userEntryStopCode)) {
                updateAddStopState(SimpleWorkState.FAILED)
                Log.d("TRACE", "Duplicate stop code.")
                return@launch
            }

            val stop = repo.getStopByStopCode(userEntryStopCode)
            val transitStop = TransitStop(stop.stopCode, stop.stopName)
            addTransitStop(transitStop)
            viewModelScope.launch {
                repo.addUserSavedTransitStop(transitStop)
            }

            updateAddStopState(SimpleWorkState.SUCCESS)
        }
    }

    fun addTransitStop(transitStop: TransitStop) {
        _savedTransitStopsState.update { state ->
            state.copy(
                userSavedTransitStops = state.userSavedTransitStops + transitStop
            )
        }
    }

    /**
     * Removes a given TransitStop from the savedTransitStop state.
     * TODO: double-check this does nothing if input doens't exist in list.
     */
    fun removeTransitStop(transitStop: TransitStop) {
        _savedTransitStopsState.update { state ->
            state.copy(
                userSavedTransitStops = state.userSavedTransitStops - transitStop
            )
        }
    }

    /**
     * Searches user-saved TransitStop list for a given stopcode, and removes if found.
     * Also replaces corresponding value in the nextArrivals map with an empty list.
     * Returns early if no TransitStop entry is found.
     */
    fun removeTransitStopByStopCode(stopCode: String) {
        val transitStop = _savedTransitStopsState.value.userSavedTransitStops.find { it.stopCode == stopCode }
        if (transitStop == null) {
            Log.e("VIEWMODEL",  "Error: Tried to remove transit stop, but could not find stopcode $stopCode.")
            return
        }
        removeTransitStop(transitStop)
        viewModelScope.launch {
            repo.removeUserSavedTransitStop(transitStop.stopCode)
        }
        updateNextArrivals(stopCode, emptyList())
    }

    fun loadUserSavedTransitStops() {
        viewModelScope.launch {
            val transitStops = repo.getAllUserSavedTransitStops()
            for (transitStop in transitStops) {
                addTransitStop(transitStop)
            }
        }
    }

    fun updateShowStopRenameDialog(newState: Boolean) {
        _savedTransitStopsState.update { it.copy(showStopRenameDialog = newState) }
    }

    fun updateUserEntryNewStopName(newStopName: String) {
        _savedTransitStopsState.update { it.copy(userEntryNewStopName = newStopName) }
    }

    fun updateShowRemoveStopAlertDialog(newState: Boolean) {
        _savedTransitStopsState.update { it.copy(showRemoveStopDialog = newState) }
    }

    fun updateLongClickedTransitStop(newStopCode: String?, newStopName: String?) {
        _savedTransitStopsState.update { it.copy(
            longClickedStopCode = newStopCode,
            longClickedStopName = newStopName
        )}
    }

    fun updateLongClickedHeadsign(newHeadsign: String?) {
        _savedTransitStopsState.update { it.copy(longClickedHeadsign = newHeadsign) }
    }

    fun updateShowIgnoreHeadsignDialog(newState: Boolean) {
        _savedTransitStopsState.update { it.copy(showIgnoreHeadsignDialog = newState) }
    }

    fun addHeadsignToIgnoreListForTransitStop(stopCode: String, headsign: String) {
        _savedTransitStopsState.update { state ->
            state.copy(
                userSavedTransitStops = state.userSavedTransitStops.map { transitStop ->
                    if (transitStop.stopCode == stopCode) {
                        transitStop.copy(ignoreList = transitStop.ignoreList + headsign)
                    } else {
                        transitStop
                    }
                }
            )
        }

        // Persist change in DB.
        viewModelScope.launch {
            val transitStop = savedTransitStopsState.value.userSavedTransitStops.find { it.stopCode == stopCode }
            if (transitStop == null) {
                Log.e("VIEWMODEL::addHeadsignToIgnoreListForTransitStop", "Failed to find stopcode: $stopCode in savedtransitStopsState.userSavedTransitstops")
                return@launch
            }
            repo.addUserSavedTransitStop(transitStop)
        }
    }

    fun clearIgnoreListForTransitStop(stopCode: String) {
        _savedTransitStopsState.update { state ->
            state.copy(
                userSavedTransitStops = state.userSavedTransitStops.map { transitStop ->
                    if (transitStop.stopCode == stopCode) {
                        transitStop.copy(ignoreList = emptySet())
                    } else {
                        transitStop
                    }
                }
            )
        }

        // Persist change in DB.
        viewModelScope.launch {
            val transitStop = savedTransitStopsState.value.userSavedTransitStops.find { it.stopCode == stopCode }
            if (transitStop == null) {
                Log.e("VIEWMODEL::clearIgnoreListForTransitStop", "Failed to find stopcode: $stopCode in savedtransitStopsState.userSavedTransitstops")
                return@launch
            }
            repo.addUserSavedTransitStop(transitStop)
        }
    }

    fun renameExternalStopName(stopCode: String) {
        _savedTransitStopsState.update { state ->
            state.copy(
                userSavedTransitStops = state.userSavedTransitStops.map { transitStop ->
                    if (transitStop.stopCode == stopCode) {
                        val newStopName = savedTransitStopsState.value.userEntryNewStopName
                        transitStop.copy(externalStopName = newStopName)
                    } else {
                        transitStop
                    }
                }
            )
        }
        updateUserEntryNewStopName("")

        // Persist change in DB.
        viewModelScope.launch {
            val transitStop = savedTransitStopsState.value.userSavedTransitStops.find { it.stopCode == stopCode }
            if (transitStop == null) {
                Log.e("VIEWMODEL::clearIgnoreListForTransitStop", "Failed to find stopcode: $stopCode in savedtransitStopsState.userSavedTransitstops")
                return@launch
            }
            repo.addUserSavedTransitStop(transitStop)
        }
    }

    /**
     * Adds a new {stopcode, nextArrivals} key-value pair to _nextArrivalsState.nextArrivalsMap.
     * Stopcode validation is the caller's responsibility.
     */
    fun updateNextArrivals(stopCode: String, nextArrivalsForStop: List<VehicleStopTime>) {
        _nextArrivalsState.value.nextArrivalsMap[stopCode] = nextArrivalsForStop
    }

    fun updateLastQueriedStopCode(stopCode: String?) {
        _nextArrivalsState.update { it.copy(lastQueriedStopCode = stopCode) }
    }

    fun setQuerySuccessState(newState: Boolean) {
        _transitState.update { it.copy(eQuerySuccess = newState) }
    }

    fun setQueryFailedState(newState: Boolean) {
        _transitState.update { it.copy(eQueryFailed = newState) }
    }

    fun updateIsLoading(newState: Boolean) {
        _gtfsStaticDataImportState.update { it.copy(isLoading = newState) }
    }

    /**
     * Resets TransitViewModel's _gtfsStaticDataImportState:
     *  isLoading = false
     *  progress = 0 (for all GTFS Static Data tables)
     */
    fun resetStaticImportState() {
        updateIsLoading(false)
        for (tableName in StaticDataTableName.entries) {
            updateImportProgress(tableName, 0)
        }
    }

    /**
     * Updates the progress value (0-100) for importing a given GTFS StaticData file.
     */
    fun updateImportProgress(table: StaticDataTableName, progress: Int, logOutput: Boolean = false) {
        if (progress !in 0..100) {
            throw IllegalArgumentException("Invalid GTFS Static Data import progress value: $progress")
        }

        fun logProgress(tableName: String, progress: Int) {
            Log.d(tableName, "Imported: $progress%")
        }

        when (table) {
            StaticDataTableName.ROUTES -> {
                _gtfsStaticDataImportState.update { it.copy(progRoutes = progress) }
                if (logOutput) logProgress(table.name, gtfsStaticDataImportState.value.progRoutes)
            }
            StaticDataTableName.TRIPS -> {
                _gtfsStaticDataImportState.update { it.copy(progTrips = progress) }
                if (logOutput) logProgress(table.name, gtfsStaticDataImportState.value.progTrips)
            }
            StaticDataTableName.CALENDAR -> {
                _gtfsStaticDataImportState.update { it.copy(progCalendar = progress) }
                if (logOutput) logProgress(table.name, gtfsStaticDataImportState.value.progCalendar)
            }
            StaticDataTableName.CALENDAR_DATES -> {
                _gtfsStaticDataImportState.update { it.copy(progCalendarDates = progress) }
                if (logOutput) logProgress(table.name, gtfsStaticDataImportState.value.progCalendarDates)
            }
            StaticDataTableName.STOPS -> {
                _gtfsStaticDataImportState.update { it.copy(progStops = progress) }
                if (logOutput) logProgress(table.name, gtfsStaticDataImportState.value.progStops)
            }
            StaticDataTableName.STOP_TIMES -> {
                _gtfsStaticDataImportState.update { it.copy(progStopTimes = progress) }
                if (logOutput) logProgress(table.name, gtfsStaticDataImportState.value.progStopTimes)
            }
        }
    }
}

// General purpose state class
data class TransitState(
    val realtimeFeed: FeedMessage = FeedMessage.getDefaultInstance(),
    val userEntryStopCode: String = "",
    val eQuerySuccess: Boolean = false,
    val eQueryFailed: Boolean = false,
    val userTransitStopsLoaded: Boolean = false
)

// State class for GTFS Static Data import operations
data class GTFSStaticDataImportProgressState(
    val isLoading: Boolean = false,
    val progRoutes: Int = 0,
    val progTrips: Int = 0,
    val progCalendar: Int = 0,
    val progCalendarDates: Int = 0,
    val progStops: Int = 0,
    val progStopTimes: Int = 0
)

// State class for managing user-saved TransitStops
data class SavedTransitStopsState(
    val addNewStopWorkState: SimpleWorkState = SimpleWorkState.STANDBY,
    val userSavedTransitStops: List<TransitStop> = emptyList(),
    val showStopRenameDialog: Boolean = false,
    val userEntryNewStopName: String = "",
    val showIgnoreHeadsignDialog: Boolean = false,
    val showRemoveStopDialog : Boolean = false,
    val longClickedStopCode : String? = null,
    val longClickedStopName : String? = null,
    val longClickedHeadsign : String? = null
)

// State class for when user queries for a stop's next arrivals.
data class NextArrivalsState(
    val nextArrivalsMap: SnapshotStateMap<String, List<VehicleStopTime>> = mutableStateMapOf<String, List<VehicleStopTime>>(),
    val lastQueriedStopCode: String? = null
)

enum class SimpleWorkState { STANDBY, IN_PROGRESS, SUCCESS, FAILED }