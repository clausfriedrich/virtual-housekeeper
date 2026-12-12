package de.clausfriedrich.virtualhousekeeper.ccu;

import java.util.Map;

/** Reading and writing the system variables of the CCU. */
public interface CcuSystemVariables extends AutoCloseable {

	/**
	 * All system variables by name.
	 *
	 * @throws CcuException if the CCU cannot be reached or answers with an error
	 */
	Map<String, CcuSystemVariable> readAll();

	/**
	 * Current value of one system variable as text, empty if it does not exist.
	 *
	 * @throws CcuException if the CCU cannot be reached or answers with an error
	 */
	String read(String name);

	/**
	 * Sets a system variable of type logic.
	 *
	 * @throws CcuException if the CCU cannot be reached or answers with an error
	 */
	void writeBoolean(String name, boolean value);

	/**
	 * Sets a system variable of type number.
	 *
	 * @throws CcuException if the CCU cannot be reached or answers with an error
	 */
	void writeNumber(String name, java.math.BigDecimal value);

	/** Ends the session; never throws. */
	@Override
	void close();

}
