package dev.thaulow.scrib.data

import kotlinx.serialization.Serializable

@Serializable
data class Snapshot(
  val text: String,
  val cursorStart: Int,
  val cursorEnd: Int,
)

@Serializable
data class UndoStackDto(
  @Serializable(with = UndoHistorySerializer::class) val entries: UndoHistory,
  val index: Int,
)
