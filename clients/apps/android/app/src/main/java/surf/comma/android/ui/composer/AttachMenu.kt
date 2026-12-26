package surf.comma.android.ui.composer

import kotlin.math.min

/** The entries of the attachment panel, top to bottom. */
enum class AttachEntry { CAMERA, PHOTOS, FILES, MODEL }

/**
 * What the attachment panel shows for the free attachment slots, free of Android types.
 * With no slot left the attachments are disabled and a header explains why. [model]: this composer's chat has a model
 * to choose, the panel's last row.
 */
data class AttachMenuState(val remaining: Int, val max: Int, val model: Boolean = false) {
    val full: Boolean get() = remaining <= 0
    val entries: List<AttachEntry> get() = AttachEntry.entries.filter { it != AttachEntry.MODEL || model }

    fun enabled(entry: AttachEntry): Boolean = entry == AttachEntry.MODEL || !full

    companion object {
        fun of(model: ComposerModel, choosesModel: Boolean = false) =
            AttachMenuState(model.remainingSlots, model.maxAttachments, choosesModel)
    }
}

/** How the system photo picker is opened for the free slots. */
sealed interface PhotoPick {
    data object None : PhotoPick
    /** The multi-select picker needs a limit above one, so a single free slot picks one photo. */
    data object Single : PhotoPick
    data class Multiple(val limit: Int) : PhotoPick

    companion object {
        /** [systemLimit] is the picker's own cap (MediaStore.getPickImagesMaxLimit on new systems). */
        fun forRemaining(remaining: Int, systemLimit: Int): PhotoPick {
            val limit = min(remaining, systemLimit)
            return when {
                limit <= 0 -> None
                limit == 1 -> Single
                else -> Multiple(limit)
            }
        }
    }
}
