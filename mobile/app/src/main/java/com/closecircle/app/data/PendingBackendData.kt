package com.closecircle.app.data

/**
 * Zone alerts have no endpoint on `dev` yet (they are still proposals, see T-18).
 * The screens read this list through the view model, so replacing this object with a real
 * repository does not touch the UI.
 */
object PendingBackendData {
    fun alerts() = listOf(
        AlertItem("a1", AlertKind.ARRIVE, "Ana", " a ajuns la ", "Școala nr. 12", "", "07:52 · Familia Popescu", 0),
        AlertItem("a2", AlertKind.LEAVE, "Mihai", " a plecat de ", "Acasă", "", "Primită 08:10 · eveniment real 07:40", 30),
        AlertItem("a3", AlertKind.STOP, "Ioana", " a oprit partajarea", "", "", "09:15 · 1 alertă în așteptare a fost anulată", 0),
        AlertItem("a4", AlertKind.EXPIRED, "Partajarea temporară cu ", "", "Bunicii", " a expirat", "20:00 · nu te mai văd", 0),
    )
}
