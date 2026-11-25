package com.example.stepcounterdemo.tracking

import com.example.stepcounterdemo.data.SensorAnchorEntity
import com.example.stepcounterdemo.data.StepWindowEntity

fun SensorAnchorEntity.toAnchor() = Anchor(lastTotal, lastElapsedMs, lastWallMs, bootCount)

fun Anchor.toEntity() = SensorAnchorEntity(
    lastTotal = lastTotal, lastElapsedMs = lastElapsedMs, lastWallMs = lastWallMs, bootCount = bootCount
)

fun RecordedWindow.toEntity() = StepWindowEntity(
    startMs = startMs, endMs = endMs, steps = steps, bootCount = bootCount
)
