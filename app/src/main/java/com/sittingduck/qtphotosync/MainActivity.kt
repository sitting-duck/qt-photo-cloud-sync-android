package com.sittingduck.qtphotosync

import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.webkit.MimeTypeMap
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.sittingduck.qtphotosync.api.API_BASE_URL
import com.sittingduck.qtphotosync.api.PhotoItem
import com.sittingduck.qtphotosync.api.PhotoSyncApi
import com.sittingduck.qtphotosync.api.UploadCompleteRequest
import com.sittingduck.qtphotosync.api.UploadUrlRequest
import com.sittingduck.qtphotosync.util.sha256
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.util.concurrent.TimeUnit

class MainActivity : ComponentActivity() {

    private val api: PhotoSyncApi by lazy {
        Retrofit.Builder()
            .baseUrl(API_BASE_URL)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(PhotoSyncApi::class.java)
    }

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .callTimeout(180, TimeUnit.SECONDS)
        .build()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContent {
            MaterialTheme {
                PhotoListScreen(
                    onRefresh = { onPhotosLoaded, onError ->
                        lifecycleScope.launch {
                            try {
                                val response = api.getPhotos()
                                onPhotosLoaded(response.photos)
                            } catch (e: Exception) {
                                e.printStackTrace()
                                onError(e.toString())
                            }
                        }
                    },
                    onDelete = { photoId, onSuccess, onError ->
                        lifecycleScope.launch {
                            try {
                                api.deletePhoto(photoId)
                                onSuccess()
                            } catch (e: Exception) {
                                e.printStackTrace()
                                onError(e.toString())
                            }
                        }
                    },
                    onUpload = { uri, onSuccess, onError, onStatus ->
                        lifecycleScope.launch {
                            try {
                                onStatus("Reading file...")

                                val fileBytes = withContext(Dispatchers.IO) {
                                    contentResolver.openInputStream(uri)?.use { it.readBytes() }
                                } ?: throw IllegalStateException("Could not read selected file")

                                val fileName = getFileName(this@MainActivity, uri) ?: "upload.jpg"
                                val rawContentType = contentResolver.getType(uri)
                                    ?: guessMimeTypeFromName(fileName)
                                val contentType = normalizeImageContentType(rawContentType)

                                val sizeBytes = fileBytes.size.toLong()
                                val fileHash = withContext(Dispatchers.Default) {
                                    sha256(fileBytes)
                                }

                                onStatus("Requesting upload URL...")
                                val uploadUrlResponse = api.getUploadUrl(
                                    UploadUrlRequest(
                                        fileName = fileName,
                                        contentType = contentType,
                                        sizeBytes = sizeBytes,
                                        fileHash = fileHash
                                    )
                                )

                                if (uploadUrlResponse.duplicate == true) {
                                    onSuccess("Duplicate detected for $fileName. Upload skipped.")
                                    return@launch
                                }

                                val uploadUrl = uploadUrlResponse.uploadUrl
                                    ?: throw IllegalStateException("Missing uploadUrl")
                                val photoId = uploadUrlResponse.photoId
                                    ?: throw IllegalStateException("Missing photoId")
                                val s3Key = uploadUrlResponse.s3Key
                                    ?: throw IllegalStateException("Missing s3Key")

                                onStatus("Uploading to S3...")
                                val putRequest = Request.Builder()
                                    .url(uploadUrl)
                                    .put(fileBytes.toRequestBody(contentType.toMediaTypeOrNull()))
                                    .build()

                                withContext(Dispatchers.IO) {
                                    try {
                                        httpClient.newCall(putRequest).execute().use { putResponse ->
                                            if (!putResponse.isSuccessful) {
                                                throw IllegalStateException("S3 upload failed: ${putResponse.code}")
                                            }
                                        }
                                    } catch (e: Exception) {
                                        e.printStackTrace()
                                        throw IllegalStateException(
                                            "S3 upload request failed: ${e.javaClass.simpleName}: ${e.message}",
                                            e
                                        )
                                    }
                                }

                                onStatus("Finalizing upload...")
                                api.completeUpload(
                                    UploadCompleteRequest(
                                        photoId = photoId,
                                        fileName = fileName,
                                        s3Key = s3Key,
                                        contentType = contentType,
                                        sizeBytes = sizeBytes,
                                        fileHash = fileHash
                                    )
                                )

                                onSuccess("Upload complete for $fileName.")
                            } catch (e: Exception) {
                                e.printStackTrace()
                                onError(e.toString())
                            }
                        }
                    }
                )
            }
        }
    }
}

@Composable
fun PhotoListScreen(
    onRefresh: ((List<PhotoItem>) -> Unit, (String) -> Unit) -> Unit,
    onDelete: (String, () -> Unit, (String) -> Unit) -> Unit,
    onUpload: (Uri, (String) -> Unit, (String) -> Unit, (String) -> Unit) -> Unit
) {
    var photos by remember { mutableStateOf<List<PhotoItem>>(emptyList()) }
    var status by remember { mutableStateOf("Ready") }

    fun refreshPhotos() {
        status = "Loading photos..."
        onRefresh(
            { loadedPhotos ->
                photos = loadedPhotos
                status = "Loaded ${loadedPhotos.size} photos"
            },
            { error ->
                status = "Error: $error"
            }
        )
    }

    fun refreshPhotosAfterUpload(successMessage: String) {
        status = "$successMessage Refreshing gallery..."
        onRefresh(
            { loadedPhotos ->
                photos = loadedPhotos
                status = "$successMessage Gallery now has ${loadedPhotos.size} photos"
            },
            { error ->
                status = "$successMessage But gallery refresh failed: $error"
            }
        )
    }

    LaunchedEffect(Unit) {
        refreshPhotos()
    }

    val pickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri != null) {
            onUpload(
                uri,
                { successMessage ->
                    refreshPhotosAfterUpload(successMessage)
                },
                { error ->
                    status = "Upload failed: $error"
                },
                { progressMessage ->
                    status = progressMessage
                }
            )
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize()
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "QT Photo Cloud Sync",
                style = MaterialTheme.typography.headlineSmall
            )

            Text(
                text = status,
                style = MaterialTheme.typography.bodyMedium
            )

            Button(
                onClick = { pickerLauncher.launch("image/*") }
            ) {
                Text("Pick Photo")
            }

            Button(
                onClick = { refreshPhotos() }
            ) {
                Text("Refresh")
            }

            LazyColumn(
                contentPadding = PaddingValues(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(photos) { photo ->
                    Card(
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text(
                                text = photo.fileName ?: "(no file name)",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                text = "Photo ID: ${photo.photoId}",
                                style = MaterialTheme.typography.bodySmall
                            )
                            Text(
                                text = "Type: ${photo.contentType ?: ""}",
                                style = MaterialTheme.typography.bodySmall
                            )

                            Button(
                                onClick = {
                                    status = "Deleting ${photo.fileName ?: photo.photoId}..."
                                    onDelete(
                                        photo.photoId,
                                        {
                                            status = "Deleted"
                                            refreshPhotos()
                                        },
                                        { error ->
                                            status = "Delete failed: $error"
                                        }
                                    )
                                },
                                modifier = Modifier.padding(top = 8.dp)
                            ) {
                                Text("Delete")
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun getFileName(context: Context, uri: Uri): String? {
    val cursor = context.contentResolver.query(uri, null, null, null, null) ?: return null
    cursor.use {
        val nameIndex = it.getColumnIndex("_display_name")
        if (it.moveToFirst() && nameIndex >= 0) {
            return it.getString(nameIndex)
        }
    }
    return null
}

private fun guessMimeTypeFromName(fileName: String): String? {
    val extension = fileName.substringAfterLast('.', "").lowercase()
    if (extension.isBlank()) return null
    return MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)
}

private fun normalizeImageContentType(raw: String?): String {
    if (raw != null && raw.startsWith("image/")) {
        return raw
    }
    return "image/jpeg"
}