package com.example.shiina.core.cap.image

import com.example.shiina.core.model.GeneratedImage
import com.example.shiina.core.model.ImageCapabilities
import com.example.shiina.core.model.ImageReference
import com.example.shiina.core.model.ImageRequest
import com.example.shiina.core.model.ImageResponse

/**
 * App-side image capability: call the image model, write outputs into the workspace, and save workspace images to the gallery.
 * Workspace path normalization, symlink checks, and file-handle validation are app-side; core recognizes only `/workspace/...` paths.
 */
interface ImagePort {
    /** Currently selected image model name, for records only. */
    val modelName: String

    /** What the current model can do; tools refuse unsupported calls per this before requesting. */
    val capabilities: ImageCapabilities

    /** Send one generate/edit request; on failure throws [com.example.shiina.core.model.ModelError] or [com.example.shiina.core.model.ImageError]. */
    suspend fun generate(request: ImageRequest): ImageResponse

    /** Read a reference image from the workspace; throws [com.example.shiina.core.model.ImageError] when out of bounds, not an image, or too large. */
    suspend fun readReference(path: String): ImageReference

    /** Write an image into `/workspace/out/images/`, returning the final path and byte count; writing goes through the workspace gate, never overwriting or following links. */
    suspend fun store(image: GeneratedImage, nameHint: String?, prompt: String): StoredImage

    /** Save a workspace image into the gallery `Pictures/Shiina`, returning the gallery path and content URI. */
    suspend fun saveToGallery(path: String, name: String?): SavedImage
}

/** An image already written into the workspace. */
class StoredImage(val path: String, val bytes: Int, val width: Int, val height: Int)

/** An image already saved into the gallery. */
class SavedImage(val savedAs: String, val uri: String, val bytes: Long)
