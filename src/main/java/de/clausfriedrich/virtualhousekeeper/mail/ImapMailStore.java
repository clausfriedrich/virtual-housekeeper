package de.clausfriedrich.virtualhousekeeper.mail;

import java.io.IOException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Properties;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import jakarta.mail.Address;
import jakarta.mail.AuthenticationFailedException;
import jakarta.mail.FetchProfile;
import jakarta.mail.Flags;
import jakarta.mail.Folder;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.Session;
import jakarta.mail.Store;
import jakarta.mail.UIDFolder;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.search.AndTerm;
import jakarta.mail.search.ComparisonTerm;
import jakarta.mail.search.FlagTerm;
import jakarta.mail.search.ReceivedDateTerm;
import jakarta.mail.search.SearchTerm;

/**
 * The inbox over IMAP with TLS. Each request logs in, opens the inbox read-only (IMAP EXAMINE, so
 * the server changes no flag, not even "seen"), reads and logs out again.
 */
public final class ImapMailStore implements MailStore {

	private static final Logger log = LoggerFactory.getLogger(ImapMailStore.class);

	private static final String INBOX = "INBOX";

	private final MailConfig config;

	public ImapMailStore(MailConfig config) {
		this.config = config;
	}

	/** Work on the open, read-only inbox. */
	private interface Work<T> {

		T run(Folder inbox) throws MessagingException, IOException;

	}

	private <T> T withInbox(Work<T> work) {
		Properties props = new Properties();
		props.put("mail.imaps.host", config.host());
		props.put("mail.imaps.port", Integer.toString(config.port()));
		props.put("mail.imaps.ssl.checkserveridentity", "true");
		props.put("mail.imaps.connectiontimeout", "15000");
		props.put("mail.imaps.timeout", "60000");
		props.put("mail.imaps.writetimeout", "60000");
		// Read message contents with BODY.PEEK as well, so nothing is marked as seen.
		props.put("mail.imaps.peek", "true");
		Session session = Session.getInstance(props);
		Store store = null;
		Folder inbox = null;
		try {
			store = session.getStore("imaps");
			store.connect(config.host(), config.port(), config.user(), config.password());
			inbox = store.getFolder(INBOX);
			inbox.open(Folder.READ_ONLY);
			return work.run(inbox);
		}
		catch (AuthenticationFailedException e) {
			throw new MailException("The mail server refuses the login: " + e.getMessage(), e);
		}
		catch (MessagingException | IOException e) {
			log.warn("Mail not readable: {}", e.toString());
			throw new MailException("The mailbox cannot be read: " + e.getMessage(), e);
		}
		finally {
			if (inbox != null && inbox.isOpen()) {
				try {
					inbox.close(false);
				}
				catch (MessagingException e) {
					log.debug("Closing the inbox: {}", e.toString());
				}
			}
			if (store != null) {
				try {
					store.close();
				}
				catch (MessagingException e) {
					log.debug("Logging out: {}", e.toString());
				}
			}
		}
	}

	@Override
	public Inbox inbox(Instant from, Instant to, boolean unreadOnly, int limit) {
		return withInbox(inbox -> {
			// The server compares days only (in its own zone), so ask for a day more on each side
			// and keep the exact range below.
			SearchTerm term = new AndTerm(
					new ReceivedDateTerm(ComparisonTerm.GE, Date.from(from.minus(1, ChronoUnit.DAYS))),
					new ReceivedDateTerm(ComparisonTerm.LT, Date.from(to.plus(1, ChronoUnit.DAYS))));
			if (unreadOnly) {
				term = new AndTerm(term, new FlagTerm(new Flags(Flags.Flag.SEEN), false));
			}
			Message[] found = inbox.search(term);
			FetchProfile profile = new FetchProfile();
			profile.add(FetchProfile.Item.ENVELOPE);
			profile.add(FetchProfile.Item.FLAGS);
			profile.add(UIDFolder.FetchProfileItem.UID);
			inbox.fetch(found, profile);
			List<Message> matching = new ArrayList<>();
			for (Message m : found) {
				Instant received = received(m);
				if (received != null && !received.isBefore(from) && received.isBefore(to)
						&& !(unreadOnly && m.isSet(Flags.Flag.SEEN))) {
					matching.add(m);
				}
			}
			matching.sort(Comparator.comparing(ImapMailStore::receivedOrEpoch).reversed());
			UIDFolder uids = (UIDFolder) inbox;
			long validity = uids.getUIDValidity();
			List<Mail> mails = new ArrayList<>();
			for (Message m : matching.subList(0, Math.min(limit, matching.size()))) {
				String id = validity + "-" + uids.getUID(m);
				try {
					mails.add(mail(m, id));
				}
				catch (MessagingException | IOException | RuntimeException e) {
					log.warn("Mail {} cannot be read: {}", id, e.toString());
					mails.add(new Mail(id, received(m), !m.isSet(Flags.Flag.SEEN), "", List.of(), List.of(), "",
							"", List.of(), "The housekeeper could not read this mail: " + e.getMessage()));
				}
			}
			return new Inbox(List.copyOf(mails), matching.size());
		});
	}

	@Override
	public List<Attachment> attachments(String id, List<Integer> indexes, int maxCount, long maxBytes) {
		long[] parsed = parseId(id);
		return withInbox(inbox -> {
			UIDFolder uids = (UIDFolder) inbox;
			if (uids.getUIDValidity() != parsed[0]) {
				throw new MailException("The inbox was renumbered by the server; list the mails again.");
			}
			Message m = uids.getMessageByUID(parsed[1]);
			if (m == null) {
				throw new MailException("No mail with id '" + id + "' in the inbox (any more).");
			}
			List<MailParts.Found> all = MailParts.of(m).attachments();
			for (Integer i : indexes) {
				if (i == null || i < 1 || i > all.size()) {
					throw new MailException("The mail has no attachment " + i + "; it has " + all.size() + ".");
				}
			}
			List<Attachment> result = new ArrayList<>();
			int handedOut = 0;
			for (MailParts.Found f : all) {
				if (!indexes.isEmpty() && !indexes.contains(f.info().index())) {
					continue;
				}
				if (handedOut >= maxCount) {
					result.add(new Attachment(f.info(), null,
							"more than " + maxCount + " attachments; ask for this one by its index", null));
					continue;
				}
				byte[] data = MailParts.content(f.part(), maxBytes);
				if (data == null) {
					result.add(new Attachment(f.info(), null, "larger than " + maxBytes / (1024 * 1024) + " MB", null));
					continue;
				}
				result.add(new Attachment(f.info(), data, null, MailParts.charset(f.part())));
				handedOut++;
			}
			return List.copyOf(result);
		});
	}

	static long[] parseId(String id) {
		if (id != null) {
			String[] parts = id.strip().split("-");
			if (parts.length == 2) {
				try {
					return new long[] { Long.parseLong(parts[0]), Long.parseLong(parts[1]) };
				}
				catch (NumberFormatException e) {
					// below
				}
			}
		}
		throw new MailException("'" + id + "' is not a mail id from list_mails.");
	}

	static Mail mail(Message m, String id) throws MessagingException, IOException {
		MailParts parts = MailParts.of(m);
		return new Mail(id, received(m), !m.isSet(Flags.Flag.SEEN), first(m.getFrom()), addresses(
				m.getRecipients(Message.RecipientType.TO)), addresses(m.getRecipients(Message.RecipientType.CC)),
				m.getSubject() == null ? "" : m.getSubject(), parts.text(),
				parts.attachments().stream().map(MailParts.Found::info).toList(), null);
	}

	private static Instant received(Message m) throws MessagingException {
		Date d = m.getReceivedDate();
		if (d == null) {
			d = m.getSentDate();
		}
		return d == null ? null : d.toInstant();
	}

	private static Instant receivedOrEpoch(Message m) {
		try {
			Instant i = received(m);
			return i == null ? Instant.EPOCH : i;
		}
		catch (MessagingException e) {
			return Instant.EPOCH;
		}
	}

	private static String first(Address[] addresses) {
		List<String> list = addresses(addresses);
		return list.isEmpty() ? "" : list.getFirst();
	}

	private static List<String> addresses(Address[] addresses) {
		if (addresses == null) {
			return List.of();
		}
		return Arrays.stream(addresses)
			.map(a -> a instanceof InternetAddress ia ? ia.toUnicodeString() : a.toString())
			.toList();
	}

}
