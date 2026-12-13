package com.simohypers.limusic.media3.carapp

import android.graphics.Bitmap
import android.graphics.Color
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.CarIcon
import androidx.car.app.model.Header
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.Pane
import androidx.car.app.model.PaneTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.lifecycleScope
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import com.simohypers.limusic.domain.repository.InPersonHost
import com.simohypers.limusic.domain.repository.ListenTogetherRepository
import com.simohypers.limusic.media3.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

internal class InPersonCarScreen(carContext: CarContext) : Screen(carContext), KoinComponent {
    private val host: InPersonHost by inject()
    private val repository: ListenTogetherRepository by inject()
    private var loading = false
    private var code = ""
    private var image: CarIcon? = null

    init {
        openRoom()
        lifecycleScope.launch {
            repository.room.map { Triple(it.inviteCode to it.isHost, it.connection to it.error, it.joinRequests.firstOrNull()) }
                .distinctUntilChanged()
                .collect { invalidate() }
        }
    }

    private fun openRoom() {
        if (loading) return
        loading = true
        image = null
        invalidate()
        lifecycleScope.launch {
            val link = host.open()
            if (link != null) {
                code = repository.room.value.inviteCode
                image = withContext(Dispatchers.Default) { qrImage(link) }
            }
            loading = false
            invalidate()
        }
    }

    override fun onGetTemplate(): Template {
        val header = Header.Builder().setStartHeaderAction(Action.BACK)
            .setTitle(carContext.getString(R.string.car_room)).build()
        val room = repository.room.value
        val qr = image
        if (loading) return PaneTemplate.Builder(Pane.Builder().setLoading(true).build()).setHeader(header).build()
        if (!room.inRoom && room.pendingJoinCode == null) {
            val message = if (room.error == "session_expired") R.string.car_room_expired else R.string.car_room_error
            return MessageTemplate.Builder(carContext.getString(message)).setHeader(header)
                .addAction(Action.Builder().setTitle(carContext.getString(R.string.car_room_new))
                    .setOnClickListener { if (!repository.room.value.inRoom) openRoom() }.build())
                .build()
        }
        if (room.isHost && room.inPerson && !room.isConnected) {
            return MessageTemplate.Builder(carContext.getString(R.string.car_room_offline)).setHeader(header).build()
        }
        if (qr == null || !room.isConnected || !room.isHost || room.inviteCode != code) {
            return MessageTemplate.Builder(carContext.getString(R.string.car_room_error)).setHeader(header).build()
        }
        val pane = Pane.Builder().setImage(qr)
            .addRow(Row.Builder().setTitle(carContext.getString(R.string.car_room_scan)).addText(code).build())
        room.joinRequests.firstOrNull()?.let { request ->
            pane.addRow(Row.Builder().setTitle(request.username).build())
            pane.addAction(Action.Builder().setTitle(carContext.getString(R.string.car_room_accept))
                .setOnClickListener { repository.approveJoin(request.userId) }.build())
            pane.addAction(Action.Builder().setTitle(carContext.getString(R.string.car_room_decline))
                .setOnClickListener { repository.rejectJoin(request.userId) }.build())
        }
        return PaneTemplate.Builder(pane.build()).setHeader(header).build()
    }

    private fun qrImage(link: String): CarIcon {
        val matrix = QRCodeWriter().encode(link, BarcodeFormat.QR_CODE, 480, 480)
        val pixels = IntArray(matrix.width * matrix.height) { index ->
            if (matrix[index % matrix.width, index / matrix.width]) Color.BLACK else Color.WHITE
        }
        val bitmap = Bitmap.createBitmap(pixels, matrix.width, matrix.height, Bitmap.Config.ARGB_8888)
        return CarIcon.Builder(IconCompat.createWithBitmap(bitmap)).build()
    }
}
