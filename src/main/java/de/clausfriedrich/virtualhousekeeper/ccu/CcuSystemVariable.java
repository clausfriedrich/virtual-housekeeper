package de.clausfriedrich.virtualhousekeeper.ccu;

/**
 * A system variable as the CCU reports it.
 *
 * @param name  name in the CCU
 * @param type  type as the CCU names it: {@code LOGIC}, {@code NUMBER}, {@code LIST}, {@code STRING}, {@code ALARM}
 * @param value current value as text, e.g. {@code true} or {@code 16.000000}
 */
public record CcuSystemVariable(String name, String type, String value) {

}
