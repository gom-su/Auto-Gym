package com.example.workoutpoc.proposal

import com.example.workoutpoc.planning.LoadBasis
import com.example.workoutpoc.planning.LoadUnit
import com.example.workoutpoc.planning.PrescribedLoad
import kotlin.math.abs

/** Exact, by the definition of the pound. */
private const val KG_PER_LB = 0.45359237
/** Closer than this, two loads are the same weight in each unit: the plates in lb never add up to a load in kg exactly. */
private const val SAME_WEIGHT = 0.01
private val WEIGHTS = setOf(LoadUnit.KG, LoadUnit.LB)

private val PrescribedLoad.kilograms get() = if (unit == LoadUnit.LB) value * KG_PER_LB else value

/** Heaviest load in each unit and basis. */
internal typealias TopLoads = Map<Pair<LoadUnit, LoadBasis>, Double>
internal fun topLoads(loads: List<PrescribedLoad?>): TopLoads =
    loads.filterNotNull().groupBy { it.unit to it.basis }.mapValues { (_, l) -> l.maxOf { it.value } }

/**
 * The heaviest load of an exercise before and after its loads pass between kg and lb with the same basis. The weights
 * are converted only to compare them; what is stored and shown stays in the unit each week prescribes.
 */
internal class UnitSwitch(val from: PrescribedLoad, val to: PrescribedLoad) {
    val increasePercent get() = (to.kilograms - from.kilograms) * 100 / from.kilograms
    /** 1 when the real weight goes up, -1 when it goes down, 0 when it is the same weight in the other unit. */
    val sign get() = if (abs(to.kilograms - from.kilograms) <= from.kilograms * SAME_WEIGHT) 0 else to.kilograms.compareTo(from.kilograms)
    fun covers(key: Pair<LoadUnit, LoadBasis>) = key.first in WEIGHTS && key.second == to.basis
}

/** One entry per basis that does not use the same of kg and lb on both sides. */
internal fun unitSwitches(before: TopLoads, after: TopLoads): List<UnitSwitch> {
    fun weights(loads: TopLoads) = loads.filterKeys { it.first in WEIGHTS }.map { (key, value) -> PrescribedLoad(value, key.first, key.second) }.groupBy { it.basis }
    val old = weights(before)
    return weights(after).mapNotNull { (basis, new) ->
        old[basis]?.takeIf { was -> was.map { it.unit }.toSet() != new.map { it.unit }.toSet() }
            ?.let { was -> UnitSwitch(was.maxBy { it.kilograms }, new.maxBy { it.kilograms }) }
    }
}

/** The unit the loads pass to when that is all that differs: from kg to lb, or back, each with its same basis. */
internal fun switchedUnit(before: TopLoads, after: TopLoads): LoadUnit? = WEIGHTS.firstOrNull { unit ->
    val other = (WEIGHTS - unit).single()
    before.keys != after.keys && (after.keys - before.keys).all { (u, basis) -> u == unit && (other to basis) in before } &&
        (before.keys - after.keys).all { (u, basis) -> u == other && (unit to basis) in after }
}
