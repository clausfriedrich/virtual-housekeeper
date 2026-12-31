package de.clausfriedrich.virtualhousekeeper.cameras;

import java.io.IOException;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.time.Duration;

/**
 * Asks a device directly whether it is there, by opening a TCP connection. A refused connection counts
 * as an answer too: the device is on, only the port is closed. A ping would need special rights in the
 * container.
 */
final class TcpProbe implements CameraWatch.Probe {

	private final Duration timeout;

	TcpProbe(Duration timeout) {
		this.timeout = timeout;
	}

	@Override
	public boolean answers(CameraWatchSettings.Address address) {
		try (Socket socket = new Socket()) {
			// Only IP addresses are allowed, so no name is looked up here.
			socket.connect(new InetSocketAddress(InetAddress.getByName(address.ip()), address.port()),
					(int) timeout.toMillis());
			return true;
		}
		catch (ConnectException e) {
			return e.getMessage() != null && e.getMessage().contains("refused");
		}
		catch (IOException e) {
			return false;
		}
	}

}
