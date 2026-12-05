package io.siggi.togethertunes.ui.library

import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import io.siggi.togethertunes.shared.viewmodel.LibraryListViewModel
import io.siggi.togethertunes.shared.viewmodel.SearchDropState
import io.siggi.togethertunes.shared.viewmodel.SearchDropViewModel

// The store build's copies of the search's slots (PLAN.md A12): empty.

@Suppress("UNUSED_PARAMETER")
@Composable
internal fun SearchDropTop(drop: SearchDropViewModel, s: SearchDropState) = Unit

@Suppress("UNUSED_PARAMETER")
@Composable
internal fun SearchDropExtraResults(drop: SearchDropViewModel, s: SearchDropState, wide: Boolean) = Unit

@Suppress("UNUSED_PARAMETER")
@Composable
internal fun rememberListExtraItems(vm: LibraryListViewModel?, wide: Boolean): LazyListScope.() -> Unit = {}
