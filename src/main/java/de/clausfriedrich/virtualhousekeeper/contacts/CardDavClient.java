package de.clausfriedrich.virtualhousekeeper.contacts;

import java.util.List;

/** Reads the contacts of all address books of the account. */
public interface CardDavClient {

	/**
	 * @return the vCards as text
	 * @throws ContactsException if the address books cannot be read
	 */
	List<String> vCards();

}
