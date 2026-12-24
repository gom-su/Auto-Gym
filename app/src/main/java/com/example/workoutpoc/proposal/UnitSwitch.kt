package com.example.workoutpoc.proposal

import com.example.workoutpoc.planning.LoadBasis
import com.example.workoutpoc.planning.LoadUnit
import com.example.workoutpoc.planning.PrescribedLoad
import kotlin.math.abs

/** Exact, by the definition of the pound. */
private const val KG_PER_LB = 0.45359237
/** Closer than this, two loads are the same weight in each unit: the plates in lb never add up to a load in kg exactly. */
private const val SAME_WEIGHT = 0.01
/**
 * A number this near the one in the other unit was copied, maybe with a step of progress or a small cut on top. Converted,
 * it would be 2.2 times larger or smaller, so nothing in between is close to this limit.
 */
private const val SAME_NUMBER = 0.10
private val WEIGHTS = setOf(LoadUnit.KG, LoadUnit.LB)

internal fun kilograms(value: Double, pounds: Boolean) = if (pounds) value * KG_PER_LB else value
internal fun sameWeight(from: Double, to: Double) = abs(to - from) <= from * SAME_WEIGHT
internal val PrescribedLoad.kilograms get() = kilograms(value, unit == LoadUnit.LB)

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
    val sign get() = if (sameWeight(from.kilograms, to.kilograms)) 0 else to.kilograms.compareTo(from.kilograms)
    /** What [to] weighs in the unit of [from], and the other way round. */
    val toInOldUnit get() = if (from.unit == LoadUnit.LB) to.kilograms / KG_PER_LB else to.kilograms
    val fromInNewUnit get() = if (to.unit == LoadUnit.LB) from.kilograms / KG_PER_LB else from.kilograms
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

/**
 * The heaviest load of [after] that has the number of a load of [before] in the other of kg and lb, with the same basis:
 * 60 kg and then 60 lb. It is not one when its real weight is among those the exercise already has: in [before], because
 * a lighter set was converted, or in [recorded], because the person trained with it and only the plan had the wrong unit.
 */
internal fun copiedNumber(before: List<PrescribedLoad>, after: List<PrescribedLoad>, recorded: List<PrescribedLoad>): UnitSwitch? {
    fun near(a: Double, b: Double) = abs(a - b) <= a * SAME_NUMBER + 1e-9
    return after.filter { it.unit in WEIGHTS && it.value > 0 }.sortedByDescending { it.kilograms }.firstNotNullOfOrNull { to ->
        val same = before.filter { it.unit in WEIGHTS && it.basis == to.basis }
        val known = (same + recorded.filter { it.unit in WEIGHTS && it.basis == to.basis }).map { it.kilograms }
        same.filter { it.unit != to.unit && near(it.value, to.value) }.minByOrNull { abs(it.value - to.value) }
            ?.takeIf { to.kilograms !in known.min() * (1 - SAME_NUMBER)..known.max() * (1 + SAME_NUMBER) }?.let { UnitSwitch(it, to) }
    }
}
