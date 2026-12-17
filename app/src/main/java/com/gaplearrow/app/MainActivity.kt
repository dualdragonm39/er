package com.gaplearrow.app

import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.*
import android.graphics.Color
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build

class MainActivity : Activity() {
    private val captureRequest=4102
    private val modelRequest=4103
    private val modelStore by lazy { ModelStore(this) }
    private lateinit var modelStatus:TextView
    private lateinit var importButton:Button
    private lateinit var deleteButton:Button

    private fun refreshModel(){ modelStatus.text=modelStore.status(); deleteButton.isEnabled=modelStore.hasImported() }

    private fun importModel(uri:Uri){
        importButton.isEnabled=false; deleteButton.isEnabled=false
        modelStatus.text="Memeriksa model..."
        Thread {
            val message=runCatching { "Berhasil diimpor: ${modelStore.import(uri)}" }
                .getOrElse { "Gagal impor: ${it.message}" }
            runOnUiThread { importButton.isEnabled=true; refreshModel(); Toast.makeText(this,message,Toast.LENGTH_LONG).show() }
        }.start()
    }
    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        if(Build.VERSION.SDK_INT>=33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS),1)
        val pad=(20*resources.displayMetrics.density).toInt()
        val layout=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL;setPadding(pad,pad,pad,pad);setBackgroundColor(Color.rgb(13,24,48)) }
        fun label(t:String,s:Float,c:Int=Color.WHITE)=TextView(this).apply{text=t;textSize=s;setTextColor(c);setPadding(0,pad/2,0,pad/2)}
        layout.addView(label("GAPLEARROW v0.9.0",26f))
        layout.addView(label("Dibuat oleh mier",13f))
        layout.addView(label("AI Assistant untuk Higgs Domino Island • mode Gaple",15f,Color.rgb(180,210,255)))
        layout.addView(label("Capture layar, OCR, pembacaan kartu otomatis, pelacak meja (kartu keluar, ujung meja, pass, kursi lawan), dan overlay. Saran berasal dari model RL (PPO + GRU) hasil notebook Colab v2; impor lewat menu Model AI.",13f,Color.LTGRAY))
        val permission=Button(this).apply{text="1. Izinkan tampil di atas aplikasi lain";setOnClickListener{if(!Settings.canDrawOverlays(this@MainActivity))startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,Uri.parse("package:$packageName")))}}
        layout.addView(permission)
        layout.addView(Button(this).apply{text="2. Mulai screen capture + assistant";setOnClickListener{
            if(!Settings.canDrawOverlays(this@MainActivity)){permission.performClick();return@setOnClickListener}
            val mgr=getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            startActivityForResult(mgr.createScreenCaptureIntent(),captureRequest)
        }})
        layout.addView(Button(this).apply{text="Hentikan assistant";setOnClickListener{stopService(Intent(this@MainActivity,OverlayService::class.java))}})
        layout.addView(label("Model AI (hasil Google Colab)",18f))
        modelStatus=label("",13f,Color.rgb(180,210,255)); layout.addView(modelStatus)
        importButton=Button(this).apply{text="Impor model (.onnx)";setOnClickListener{
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply{addCategory(Intent.CATEGORY_OPENABLE);type="*/*"},modelRequest)
        }}
        layout.addView(importButton)
        deleteButton=Button(this).apply{text="Hapus model impor";setOnClickListener{
            android.app.AlertDialog.Builder(this@MainActivity).setMessage("Hapus model yang diimpor?")
                .setPositiveButton("Hapus"){_,_->modelStore.delete();refreshModel()}
                .setNegativeButton("Batal",null).show()
        }}
        layout.addView(deleteButton)
        refreshModel()
        layout.addView(label("Alur: impor model (.onnx dari notebook v2, bagian 9) → Mulai → buka game saat ronde baru dibagikan. Ujung meja dilacak otomatis; app hanya meminta input bila ambigu. Pembacaan layar bersifat heuristik, jadi selalu periksa sebelum bermain.",12f,Color.rgb(255,210,120)))
        setContentView(ScrollView(this).apply{addView(layout)})
    }
    @Deprecated("Deprecated API retained for broad compatibility")
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?) {
        super.onActivityResult(requestCode,resultCode,data)
        if(requestCode==modelRequest){ if(resultCode==RESULT_OK) data?.data?.let{importModel(it)}; return }
        if(requestCode==captureRequest&&resultCode==RESULT_OK&&data!=null){
            val i=Intent(this,OverlayService::class.java).apply{action=OverlayService.ACTION_START_CAPTURE;putExtra(OverlayService.EXTRA_RESULT_CODE,resultCode);putExtra(OverlayService.EXTRA_RESULT_DATA,data)}
            if(Build.VERSION.SDK_INT>=26)startForegroundService(i) else startService(i)
        }
    }
}
