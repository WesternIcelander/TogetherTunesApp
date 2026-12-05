package io.siggi.togethertunes.ui.library

import androidx.compose.runtime.Composable
import io.siggi.togethertunes.shared.viewmodel.FrameExtras
import io.siggi.togethertunes.shared.viewmodel.LibraryListState
import io.siggi.togethertunes.shared.viewmodel.LibraryListViewModel

// The store build's copies of the frame's and the lists' slots (PLAN.md A12): empty.

@Suppress("UNUSED_PARAMETER")
@Composable
internal fun FrameExtraDialogs(extras: FrameExtras?) = Unit

@Suppress("UNUSED_PARAMETER")
internal fun hasListExtraButtons(state: LibraryListState): Boolean = false

@Suppress("UNUSED_PARAMETER")
@Composable
internal fun ListExtraButtons(state: LibraryListState, onExtra: () -> Unit) = Unit

@Suppress("UNUSED_PARAMETER")
internal fun listExtraAction(vm: LibraryListViewModel) = Unit
