package com.cfmoto.carwithin

/** Session-local preview test only; never persisted. */
enum class InstrumentFault(val label: String) {
    NONE("Resume Normal"), STATE("Freeze Navigation State"), MAP("Freeze Map Updates"),
    FAILURE("Snapshot Failure"), TIMEOUT("Snapshot Timeout"), FRAME("Freeze Frame Publishing"),
    INCOMPATIBLE("Incompatible Map")
}
