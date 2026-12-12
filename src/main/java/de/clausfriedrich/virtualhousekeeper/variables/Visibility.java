package de.clausfriedrich.virtualhousekeeper.variables;

/** Who may see the value of a variable. Fixed in code. */
public enum Visibility {

	/** Shown everywhere, later also on the overview without login. */
	PUBLIC,

	/** Shown only behind the admin login and to the AI. */
	ADMIN,

	/** Never shown in plain text, not even to the admin; never settable by the AI. */
	SECRET;

}
