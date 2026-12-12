/**
 * Off-policy evaluation of routing policies from decision logs whose outcomes may still be pending
 * when the log is cut (DESIGN §9). Sees only logs: never the simulator or its ground truth.
 */
package io.railguard.ope;
