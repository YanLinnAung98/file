package com.profilemanager

/**
 * Keep the selected list intact for the confirmation UI while excluding
 * protected Android system locations from permanent deletion.
 */
internal fun <T> deletableSelection(items: List<T>, isProtected: (T) -> Boolean): List<T> =
    items.filterNot(isProtected)
