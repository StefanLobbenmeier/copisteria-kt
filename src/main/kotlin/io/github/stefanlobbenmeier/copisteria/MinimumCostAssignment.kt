package io.github.stefanlobbenmeier.copisteria

// Shortest augmenting paths for rectangular assignment, adapted from SciPy's rectangular_lsap.cpp (PM Larsen).
// Copyright (c) 2001-2002 Enthought, Inc. 2003, SciPy Developers. See LICENSE-SCIPY.
internal fun minimumCostColumns(costs: Array<DoubleArray>): IntArray {
    val columnCount = costs.first().size
    val rowPrices = DoubleArray(costs.size)
    val columnPrices = DoubleArray(columnCount)
    val columnForRow = IntArray(costs.size) { -1 }
    val rowForColumn = IntArray(columnCount) { -1 }

    for (newRow in costs.indices) {
        val visitedRows = BooleanArray(costs.size)
        val visitedColumns = BooleanArray(columnCount)
        val shortest = DoubleArray(columnCount) { Double.POSITIVE_INFINITY }
        val previousRow = IntArray(columnCount) { -1 }
        // Reverse traversal and preference for an unassigned column reproduce SciPy's tie-breaking.
        val remaining = IntArray(columnCount) { columnCount - it - 1 }
        var remainingCount = columnCount
        var row = newRow
        var distance = 0.0
        var column: Int
        do {
            visitedRows[row] = true
            var best = Double.POSITIVE_INFINITY
            var bestIndex = -1
            for (index in 0 until remainingCount) {
                val candidate = remaining[index]
                val cost = distance + costs[row][candidate] - rowPrices[row] - columnPrices[candidate]
                if (cost < shortest[candidate]) {
                    shortest[candidate] = cost
                    previousRow[candidate] = row
                }
                if (shortest[candidate] < best || shortest[candidate] == best && rowForColumn[candidate] == -1) {
                    best = shortest[candidate]
                    bestIndex = index
                }
            }
            column = remaining[bestIndex]
            row = rowForColumn[column]
            distance = best
            visitedColumns[column] = true
            remaining[bestIndex] = remaining[--remainingCount]
        } while (row != -1)

        rowPrices[newRow] += distance
        for (visited in costs.indices) {
            if (visitedRows[visited] && visited != newRow) {
                rowPrices[visited] += distance - shortest[columnForRow[visited]]
            }
        }
        for (visited in 0 until columnCount) {
            if (visitedColumns[visited]) columnPrices[visited] -= distance - shortest[visited]
        }
        do {
            row = previousRow[column]
            rowForColumn[column] = row
            val oldColumn = columnForRow[row]
            columnForRow[row] = column
            column = oldColumn
        } while (row != newRow)
    }
    return columnForRow
}
