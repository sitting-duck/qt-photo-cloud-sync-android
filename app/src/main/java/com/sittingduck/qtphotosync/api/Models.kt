package com.sittingduck.qtphotosync.api

data class PhotoItem(
    val photoId: String,
    val fileName: String?,
    val imageUrl: String?,
    val uploadedAt: String?,
    val contentType: String?,
    val sizeBytes: Long?
)

data class PhotosResponse(
    val photos: List<PhotoItem> = emptyList()
)

data class UploadUrlRequest(
    val fileName: String,
    val contentType: String,
    val sizeBytes: Long,
    val fileHash: String
)

data class UploadUrlResponse(
    val duplicate: Boolean? = null,
    val uploadUrl: String? = null,
    val photoId: String? = null,
    val s3Key: String? = null
)

data class UploadCompleteRequest(
    val photoId: String,
    val fileName: String,
    val s3Key: String,
    val contentType: String,
    val sizeBytes: Long,
    val fileHash: String
)