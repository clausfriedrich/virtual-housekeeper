package de.clausfriedrich.virtualhousekeeper.ccu;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** What the admin pages and the MCP tools show about the CCU connection. */
public interface CcuStatus {

	/** For a housekeeper without CCU ({@code CCU_URL} not set). */
	CcuStatus DISABLED = new CcuStatus() {

		@Override
		public boolean enabled() {
			return false;
		}

		@Override
		public boolean reachable() {
			return false;
		}

		@Override
		public Instant lastContact() {
			return null;
		}

		@Override
		public Optional<CcuSync.Status> status(String key) {
			return Optional.empty();
		}

		@Override
		public List<CcuSync.Warning> warnings() {
			return List.of();
		}

	};

	/** Whether the CCU is configured at all. */
	boolean enabled();

	/** Whether the last attempt to reach the CCU succeeded. */
	boolean reachable();

	/** When the CCU last answered, {@code null} if never. */
	Instant lastContact();

	/** State of a variable towards the CCU; empty if it is not sent to the CCU or not checked yet. */
	Optional<CcuSync.Status> status(String key);

	/** The newest warnings, newest first. */
	List<CcuSync.Warning> warnings();

	/**
	 * The system variables of the CCU as last read, sorted by name; empty if the CCU was not read
	 * yet. While the CCU cannot be reached, the last known list stays.
	 */
	default List<CcuSystemVariable> systemVariables() {
		return List.of();
	}

}
