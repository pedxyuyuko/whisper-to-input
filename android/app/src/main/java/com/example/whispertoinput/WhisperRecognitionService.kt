/*
 * This file is part of Whisper To Input, see <https://github.com/j3soon/whisper-to-input>.
 *
 * Copyright (c) 2023-2025 Yan-Bin Diau, Johnson Sun
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful, but
 * WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program. If not, see <https://www.gnu.org/licenses/>.
 */

package com.example.whispertoinput

import android.content.Intent
import android.os.Bundle
import android.os.RemoteException
import android.speech.RecognitionService
import android.speech.SpeechRecognizer
import android.util.Log
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.stringPreferencesKey
import com.example.whispertoinput.recorder.RecorderManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.io.File

class WhisperRecognitionService : RecognitionService() {

    private val TAG = "WhisperRecognitionService"
    private var recorderManager: RecorderManager? = null

    companion object {
        private const val AUDIO_FILENAME_M4A = "recognition_audio.m4a"
        private const val AUDIO_FILENAME_OGG = "recognition_audio.ogg"
        private const val MEDIA_TYPE_M4A = "audio/mp4"
        private const val MEDIA_TYPE_OGG = "audio/ogg"
    }

    override fun onCreate() {
        super.onCreate()
        recorderManager = RecorderManager(this)
    }

    override fun onDestroy() {
        super.onDestroy()
        recorderManager?.stop()
    }

    override fun onStartListening(recognizerIntent: Intent, listener: Callback) {
        Log.d(TAG, "onStartListening")

        val useOggFormat = getUseOggFormat()

        recorderManager?.stop()

        val audioFile = File(externalCacheDir, if (useOggFormat) AUDIO_FILENAME_OGG else AUDIO_FILENAME_M4A)
        if (audioFile.exists()) {
            audioFile.delete()
        }

        recorderManager?.let { mgr ->
            mgr.setOnUpdateMicrophoneAmplitude {}
            mgr.start(this, audioFile.absolutePath, useOggFormat)
        } ?: run {
            listener.error(SpeechRecognizer.ERROR_SERVER)
            return
        }

        try {
            listener.readyForSpeech(Bundle())
        } catch (e: RemoteException) {
            Log.e(TAG, "readyForSpeech failed", e)
        }
    }

    override fun onStopListening(listener: Callback) {
        Log.d(TAG, "onStopListening")

        recorderManager?.stop()

        val useOggFormat = getUseOggFormat()
        val audioFile = File(externalCacheDir, if (useOggFormat) AUDIO_FILENAME_OGG else AUDIO_FILENAME_M4A)
        if (!audioFile.exists()) {
            try {
                listener.error(SpeechRecognizer.ERROR_NO_MATCH)
            } catch (e: RemoteException) {
                Log.e(TAG, "error callback failed", e)
            }
            return
        }

        val mediaType = if (useOggFormat) MEDIA_TYPE_OGG else MEDIA_TYPE_M4A
        handleResults(listener, audioFile, mediaType)
    }

    override fun onCancel(listener: Callback) {
        Log.d(TAG, "onCancel")

        recorderManager?.stop()

        val useOggFormat = getUseOggFormat()
        val audioFile = File(externalCacheDir, if (useOggFormat) AUDIO_FILENAME_OGG else AUDIO_FILENAME_M4A)
        audioFile.delete()

        try {
            listener.error(SpeechRecognizer.ERROR_CLIENT)
        } catch (e: RemoteException) {
            Log.e(TAG, "error callback failed", e)
        }
    }

    private fun handleResults(listener: Callback, audioFile: File, mediaType: String) {
        val whisperTranscriber = WhisperTranscriber()

        whisperTranscriber.transcribeSync(
            this,
            audioFile.absolutePath,
            mediaType,
            { text ->
                val results = Bundle()
                val recognitionResults = ArrayList<String>()
                if (text.isNotEmpty()) {
                    recognitionResults.add(text)
                }
                results.putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, recognitionResults)
                try {
                    listener.results(results)
                } catch (e: RemoteException) {
                    Log.e(TAG, "results callback failed", e)
                }
            },
            { errorMessage ->
                Log.e(TAG, "Transcription error: $errorMessage")
                try {
                    listener.error(SpeechRecognizer.ERROR_NO_MATCH)
                } catch (e: RemoteException) {
                    Log.e(TAG, "error callback failed", e)
                }
            }
        )
    }

    private fun getUseOggFormat(): Boolean {
        return runCatching {
            java.util.concurrent.CompletableFuture<Boolean>().apply {
                CoroutineScope(Dispatchers.Main).launch {
                    val backend = dataStore.data.map { prefs: Preferences ->
                        prefs[SPEECH_TO_TEXT_BACKEND] ?: getString(R.string.settings_option_openai_api)
                    }.first()
                    complete(backend == getString(R.string.settings_option_nvidia_nim))
                }
            }.get(5000, java.util.concurrent.TimeUnit.MILLISECONDS)
        }.getOrDefault(false)
    }
}
