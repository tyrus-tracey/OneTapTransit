package com.example.onetaptransit.staticdata

import android.util.Log
import com.example.onetaptransit.TransitStop
import com.example.onetaptransit.consts.HOURS_PER_DAY
import com.example.onetaptransit.consts.SECONDS_PER_DAY
import com.example.onetaptransit.transitStopToUserSavedTransitStop
import com.example.onetaptransit.userSavedTransitStopToTransitStop
import com.example.onetaptransitprivate.ServiceTime
import com.jsoizo.kotlincsv.csvReader
import com.jsoizo.kotlincsv.reader.read
import com.jsoizo.kotlincsv.reader.withHeader
import de.jonasbroeckmann.kzip.Zip
import kotlinx.coroutines.CancellationException
import kotlinx.io.buffered
import kotlinx.io.files.Path
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale
import javax.inject.Inject

class StaticDataRepository @Inject constructor(
    private val staticDataDao: StaticDataDao
) {
    @JvmName("insertMultipleRoutesBlocking")
    fun insertMultipleBlocking(routes: List<Route>) : List<Long> {
        return staticDataDao.InsertRoutesBlocking(routes)
    }

    @JvmName("insertMultipleTripsBlocking")
    fun insertMultipleBlocking(trips: List<Trip>) : List<Long> {
        return staticDataDao.InsertTripsBlocking(trips)
    }

    @JvmName("insertMultipleStopsBlocking")
    fun insertMultipleBlocking(stops: List<Stop>) : List<Long> {
        return staticDataDao.InsertStopsBlocking(stops)
    }
    @JvmName("insertMultipleStopTimesBlocking")
    fun insertMultipleBlocking(stop_times: List<StopTime>) : List<Long> {
        return staticDataDao.InsertStopTimesBlocking(stop_times)
    }
    @JvmName("insertMultipleCalendarsBlocking")
    fun insertMultipleBlocking(calendars: List<Calendar>) : List<Long> {
        return staticDataDao.InsertCalendarsBlocking(calendars)
    }

    @JvmName("insertMultipleCalendarsDatesBlocking")
    fun insertMultipleBlocking(calendarDates: List<CalendarDate>) : List<Long> {
        return staticDataDao.InsertCalendarDatesBlocking(calendarDates)
    }

    suspend fun truncateAllTables() {
        staticDataDao.truncateRoute()
        staticDataDao.truncateTrip()
        staticDataDao.truncateCalendar()
        staticDataDao.truncateCalendarDate()
        staticDataDao.truncateStop()
        staticDataDao.truncateStopTime()
    }

    /** For a given stop, return the next scheduled arrivals for all routes (grouped by trip headsign)*/
    suspend fun getNextScheduledArrival(stopCode: String, show_debug: Boolean) : List<VehicleStopTime> {
        // Assuming schedule times don't exceed 48:00:00, if so extend (could query for max timestamp in order to make sure)
        // represents how many days to look back for querying next arrival
        // for example, if querying at 1:15AM, we should query:
        //  - today     @ 01:15:00 (4500)
        //  - yesterday @ 25:15:00 (90900)

        /* e.g. from today:
            {"20", "Victoria/To41st",   4500,   4500, 1098402, 21},
            {"20", "Victoria/ToMarine", 4500,   4500, 1103399, 21},
            {"N20", "Victoria",         7200,   7200, 1929838, 21}
          then from yesterday:
            {"20", "Victoria/ToMarine", 90900,  90900, 1103399, 21},
            {"N20", "Victoria",         93600,  93600, 1929838, 21}

         We should pick:
            {"20", "Victoria/To41st",   4500,   4500, 1098402, 21},
            {"20", "Victoria/ToMarine", 90900,  90900, 1103399, 21},
            {"N20", "Victoria",         93600,  93600, 1929838, 21}
         */
        val lookbackDaysOffset = 1

        val candidates = mutableListOf<VehicleStopTime>()
        for (dayOffset in 0..lookbackDaysOffset) {
            val now = LocalDate.now().minusDays(dayOffset.toLong())
            val date = now.format(DateTimeFormatter.BASIC_ISO_DATE).toString()
            val weekday = now.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.CANADA)

            val h = LocalTime.now().hour + (dayOffset * HOURS_PER_DAY)
            val m = LocalTime.now().minute
            val s = LocalTime.now().second
            val time = ServiceTime(h, m , s)

            if (show_debug) Log.d("INPUT", listOf(stopCode, date, weekday.toString(), time.toString()).toString())
            candidates += staticDataDao.getNextScheduledArrivalForStop(stopCode, date, weekday.toString(), time.time)
        }

        val nextArrivals = mutableListOf<VehicleStopTime>()
        val byTripHeadsigns = candidates.groupBy { it.tripHeadsign }

        for (headsign in byTripHeadsigns.keys)  {
            val trips = byTripHeadsigns[headsign] ?: emptyList()
            nextArrivals += trips.minBy { it.arrivalTime.time % SECONDS_PER_DAY }
        }

        return nextArrivals
    }

    /**
     * If the stopcode matches AT LEAST one Stop row, returns true.
     * Returns false if no matches found.
     */
    suspend fun validateStopCode(stopCode: String) : Boolean {
        val stops = staticDataDao.getStopsByStopCode(stopCode)
        return !stops.isEmpty()
    }

    /**
     * Returns a Stop row with matching stop code.
     * If there are multiple matches (theoretically shouldn't), it will choose the lowest stop ID.
     */
    suspend fun getStopByStopCode(stopCode: String) : Stop {
        return staticDataDao.getStopsByStopCode(stopCode).first()
    }

    /**
     * Import a given archived static data file to the Room DB.
     * INPUTS:
     *  dataArchive: Zip object representing the actual archive file.
     *  dataFilename: The filename of the file within dataArchive that is to be read.
     *  dataRowToEntity: Function that converts a parsed row into an Entity recognizable by the DB.
     *  insertBatchToDB: Function that inserts a batch of Entity objects into the DB.
     *  onProgress: Function that displays current # of bytes read out of the total file size.
     * */
    suspend fun <EntityType> importDataToDB(
        dataArchive: Zip,
        dataFilename: String,
        dataRowToEntity: (LinkedHashMap<String, String>) -> EntityType,
        insertBatchToDB: (List<EntityType>) -> List<Long>,
        onProgress: (bytesReadSoFar: Long, totalBytes: Long) -> Unit = { _, _ -> },
        isCancelled: () -> Boolean,
        log_output: Boolean = false
    ) {
        val BUF_SIZE = 5000
        var n_batches = 0
        var n_rows : Long = 0

        // Returns # of rows inserted into DB.
        fun insertThenClearBuffer(buf: ArrayList<EntityType>) {
            if (isCancelled()) {
                throw CancellationException("$dataFilename import cancelled.")
            }
            val insertedRows = insertBatchToDB(buf)
            val batch_insert_count = insertedRows.last() - insertedRows.first() + 1
            n_batches += 1
            n_rows += batch_insert_count
            if (log_output) Log.d(dataFilename.uppercase(), "Batch $n_batches: $batch_insert_count rows.   $n_rows total.")

            buf.clear()
            buf.ensureCapacity(BUF_SIZE)
        }

        dataArchive.entry(Path(dataFilename)) {
            val buf = ArrayList<EntityType>(BUF_SIZE)
            val reader = csvReader()

            val entrySource = readToSource()
            val countingSource = CountingSource(
                entrySource,
                { bytesReadSoFar ->
                    onProgress(bytesReadSoFar, uncompressedSize.toLong())
                }
            ).buffered()

            reader.read(source = countingSource) { rows ->
                if (log_output) Log.d("importDataToDB", "- - - BEGIN READ: ${dataFilename.uppercase()} - - -")

                rows.withHeader().forEach { row ->
                    buf.add(dataRowToEntity(row))
                    if (buf.size >= BUF_SIZE) {
                        insertThenClearBuffer(buf)
                    }
                }

                if (!buf.isEmpty()) {
                    insertThenClearBuffer(buf)
                }
            }
            if (log_output) Log.d("importDataToDB","${dataFilename.uppercase()}: Inserted $n_rows total rows across $n_batches batches.")
            countingSource.close()
        }
    }

    suspend fun getAllUserSavedTransitStops() : List<TransitStop> {
        return staticDataDao.getAllUserSavedTransitStops().map { userSavedTransitStop ->
            userSavedTransitStopToTransitStop(userSavedTransitStop)
        }
    }

    suspend fun addUserSavedTransitStop(transitStop: TransitStop) {
        staticDataDao.InsertUserSavedTransitStops(
            listOf(transitStopToUserSavedTransitStop(transitStop))
        )
    }

    suspend fun removeUserSavedTransitStop(stopCode: String) : Boolean {
        val userSavedTransitStop = staticDataDao.getUserSavedTransitStopByStopCode(stopCode)
        if (userSavedTransitStop.isEmpty()) {
            Log.e("REPO::removeUserSavedTransitStop", "Failed to find transit stop with PK: $stopCode in DB.")
            return false
        }

        if (staticDataDao.DeleteUserSavedTransitStop(userSavedTransitStop.first()) == 0) {
            Log.e("REPO::removeUserSavedTransitStop", "Failed to delete transit stop with PK: $stopCode from DB.")
            return false
        }
        return true
    }
}