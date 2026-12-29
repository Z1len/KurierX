package cz.courierledger.ui

import android.app.Activity
import android.os.Bundle
import android.graphics.BitmapFactory
import android.os.SystemClock
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import cz.courierledger.ocr.ScreenReader
import cz.courierledger.trips.*
import java.io.File
import org.json.JSONObject
import org.json.JSONArray

// Isolated CI evaluation. Inputs and outputs are encrypted outside the runner.
class PrivateOcrReplay : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        Thread {
            val result=File(filesDir,"private-replay.jsonl")
            result.writeText("")
            try {
                for ((name,history,end) in listOf(Triple("list",false,Long.MAX_VALUE),Triple("history",true,Long.MAX_VALUE))) {
                    val frames=File(filesDir,name).listFiles()?.filter { it.extension=="png" }?.sortedBy { it.name } ?: error("Missing private frames")
                    val client=TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
                    val reader=ScreenReader(client)
                    val capture=ListCapture()
                    val votes=ScanVotes()
                    var rows=emptyList<Stop>()
                    for ((index,file) in frames.withIndex()) {
                        val ms=index*500L
                        if(ms>end) break
                        val bitmap=BitmapFactory.decodeFile(file.path) ?: error("Unreadable private frame")
                        val start=SystemClock.elapsedRealtime()
                        val read=reader.read(bitmap,true,history)
                        val cards=read.cards.map{it.card}
                        rows=if(history) collectDay(rows,votes.cards(cards,true,wholeDay=true))
                            else capture.read(rows,read.cards,intent.getIntExtra("orders",999),bitmap.width,bitmap.height).rows
                        fun stop(s: Stop)=JSONObject().put("address",s.address).put("name",s.fullName)
                            .put("bags",s.bags).put("tip",s.tip).put("previewTip",s.suggestedTip).put("time",s.window)
                        val output=JSONObject().put("video",name).put("ms",ms)
                            .put("latency",SystemClock.elapsedRealtime()-start).put("retries",read.retries)
                            .put("cards",JSONArray(cards.map{JSONObject().put("address",it.address).put("name",it.fullName)
                                .put("bags",it.bags).put("tip",it.tip).put("previewTip",it.suggestedTip).put("minute",it.completedMinute)
                                .put("firstName",it.firstName).put("lastName",it.lastName).put("time",it.window)}))
                            .put("rows",JSONArray(rows.map(::stop)))
                            .put("boxes",JSONArray(read.cards.map { JSONObject().put("left",it.box.left)
                                .put("top",it.box.top).put("right",it.box.right).put("bottom",it.box.bottom)
                                .put("confidence",it.box.confidence) }))
                            .put("lines",JSONArray(read.text.lines.map { JSONObject().put("text",it.text)
                                .put("left",it.left).put("top",it.top).put("right",it.right).put("bottom",it.bottom)
                                .put("confidence",it.confidence) }))
                            .put("elements",JSONArray(read.text.elements.map { JSONObject().put("text",it.text)
                                .put("left",it.left).put("top",it.top).put("right",it.right).put("bottom",it.bottom)
                                .put("confidence",it.confidence) }))
                            .put("text",read.text.lines.joinToString("\n"){it.text})
                        result.appendText(output.toString()+"\n")
                        bitmap.recycle()
                    }
                    client.close()
                }
                File(filesDir,"private-replay.done").writeText("ok")
            } catch(e: Throwable) { File(filesDir,"private-replay.done").writeText(e.stackTraceToString()) }
        }.start()
    }
}
