package com.photodedupe.app.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BrokenImage
import androidx.compose.material.icons.outlined.Photo
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import com.photodedupe.app.data.MediaStorePhotoRepository

@Composable
fun PhotoThumbnailImage(
    repository: MediaStorePhotoRepository,
    contentUri: String,
    contentDescription: String,
    modifier: Modifier = Modifier,
    sizePx: Int = 360,
    contentScale: ContentScale = ContentScale.Crop
) {
    val loadState by produceState<LoadResult>(initialValue = LoadResult.Loading, key1 = contentUri, key2 = sizePx) {
        val bmp = repository.loadThumbnail(contentUri, sizePx)
        value = if (bmp != null) {
            LoadResult.Success(bmp.asImageBitmap())
        } else {
            LoadResult.Error
        }
    }

    Box(
        modifier = modifier.background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center
    ) {
        when (val current = loadState) {
            LoadResult.Loading -> {
                Icon(
                    imageVector = Icons.Outlined.Photo,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                )
            }
            LoadResult.Error -> {
                Icon(
                    imageVector = Icons.Outlined.BrokenImage,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                )
            }
            is LoadResult.Success -> {
                Image(
                    bitmap = current.bitmap,
                    contentDescription = contentDescription,
                    contentScale = contentScale,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
    }
}

@Composable
fun PhotoHighResImage(
    repository: MediaStorePhotoRepository,
    contentUri: String,
    contentDescription: String,
    modifier: Modifier = Modifier,
    isVideo: Boolean = false
) {
    val loadState by produceState<LoadResult>(initialValue = LoadResult.Loading, key1 = contentUri, key2 = isVideo) {
        val bmp = repository.loadPreviewBitmap(contentUri, isVideo = isVideo, maxDimensionPx = 2048)
            ?: repository.loadThumbnail(contentUri, 512)
        value = if (bmp != null) {
            LoadResult.Success(bmp.asImageBitmap())
        } else {
            LoadResult.Error
        }
    }

    Box(
        modifier = modifier,
        contentAlignment = Alignment.Center
    ) {
        when (val current = loadState) {
            LoadResult.Loading -> {
                Icon(
                    imageVector = Icons.Outlined.Photo,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                )
            }
            LoadResult.Error -> {
                Icon(
                    imageVector = Icons.Outlined.BrokenImage,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error
                )
            }
            is LoadResult.Success -> {
                Image(
                    bitmap = current.bitmap,
                    contentDescription = contentDescription,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
    }
}

private sealed interface LoadResult {
    data object Loading : LoadResult
    data object Error : LoadResult
    data class Success(val bitmap: ImageBitmap) : LoadResult
}
