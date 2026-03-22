package com.sittingduck.qtphotosync.api

import okhttp3.ResponseBody
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.Path

interface PhotoSyncApi {
    @GET("photos")
    suspend fun getPhotos(): PhotosResponse

    @DELETE("photos/{photoId}")
    suspend fun deletePhoto(@Path("photoId") photoId: String)

    @POST("upload-url")
    suspend fun getUploadUrl(@Body request: UploadUrlRequest): UploadUrlResponse

    @POST("upload-complete")
    suspend fun completeUpload(@Body request: UploadCompleteRequest): ResponseBody
}
