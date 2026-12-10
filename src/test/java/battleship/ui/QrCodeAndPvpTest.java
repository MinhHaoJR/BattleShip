package battleship.ui;

import battleship.model.Board;
import battleship.model.CellState;
import battleship.model.Ship;
import battleship.model.ShipType;
import battleship.model.ShotResult;
import org.junit.jupiter.api.Test;

import javax.swing.SwingUtilities;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class QrCodeAndPvpTest {

    private static List<Ship> sampleFleet(int startRowOffset) {
        List<Ship> fleet = new ArrayList<>();
        int r = startRowOffset;
        for (ShipType t : ShipType.values()) {
            fleet.add(new Ship(t, r, 0, true));
            r += 2;
        }
        return fleet;
    }

    @Test
    void roomCodeRoundTripsCompactAndUniversalFormats() {
        String compact = PvpRoomCode.encode("192.168.1.42", CoopSession.DEFAULT_PORT);
        assertEquals(8, compact.length(), "7 chars + dash: " + compact);
        PvpRoomCode.DecodedEndpoint d1 = PvpRoomCode.decode(compact.toLowerCase());
        assertEquals("192.168.1.42", d1.hostIp());
        assertEquals(CoopSession.DEFAULT_PORT, d1.port());

        String compactOffsetPort = PvpRoomCode.encode("192.168.100.250", CoopSession.DEFAULT_PORT + 7);
        PvpRoomCode.DecodedEndpoint d2 = PvpRoomCode.decode(PvpRoomCode.QR_PREFIX + compactOffsetPort);
        assertEquals("192.168.100.250", d2.hostIp());
        assertEquals(CoopSession.DEFAULT_PORT + 7, d2.port());

        String universal = PvpRoomCode.encode("10.0.25.17", 48123);
        assertEquals(14, universal.length(), "12 chars + 2 dashes: " + universal);
        PvpRoomCode.DecodedEndpoint d3 = PvpRoomCode.decode(universal);
        assertEquals("10.0.25.17", d3.hostIp());
        assertEquals(48123, d3.port());

        PvpRoomCode.DecodedEndpoint d4 = PvpRoomCode.decode("127.0.0.1:47595");
        assertEquals("127.0.0.1", d4.hostIp());
        assertEquals(47595, d4.port());
    }

    @Test
    void roomCodeRejectsCorruptedChecksum() {
        String valid = PvpRoomCode.encode("192.168.1.42", CoopSession.DEFAULT_PORT);
        char last = valid.charAt(valid.length() - 1);
        char flipped = (last == '2') ? '3' : '2';
        String corrupted = valid.substring(0, valid.length() - 1) + flipped;
        assertThrows(IllegalArgumentException.class, () -> PvpRoomCode.decode(corrupted));
        assertThrows(IllegalArgumentException.class, () -> PvpRoomCode.decode("ABC"));
    }

    @Test
    void qrCodeEncodesAndDecodesCrispAndDesktopCapturedImages() {
        String payload7 = PvpRoomCode.toQrPayload("192.168.1.42", CoopSession.DEFAULT_PORT);
        BufferedImage qr1 = QrCodeUtil.encodeToImage(payload7, 6, 4);
        assertEquals(payload7, QrCodeUtil.decodeFromImage(qr1));

        String payload12 = PvpRoomCode.toQrPayload("10.12.34.56", 47599);
        BufferedImage qr2 = QrCodeUtil.encodeToImage(payload12, 5, 3);
        assertEquals(payload12, QrCodeUtil.decodeFromImage(qr2));

        // Simulate Robot full-screen capture with dark UI panel and centered white QR card
        BufferedImage desktop = new BufferedImage(960, 540, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = desktop.createGraphics();
        g.setColor(new Color(0x091326));
        g.fillRect(0, 0, 960, 540);
        g.setColor(new Color(0x1E3A5F));
        g.fillRoundRect(40, 40, 320, 420, 12, 12);
        g.drawImage(qr1, 480, 140, qr1.getWidth(), qr1.getHeight(), null);
        g.dispose();

        assertEquals(payload7, QrCodeUtil.decodeFromImage(desktop),
                "Decoder must locate and decode QR inside a larger dark UI screenshot");
    }

    @Test
    void tcpPvpSetupReadyBattleAndRematchLifecycle() throws Exception {
        CoopSession host = new CoopSession();
        CoopSession client = new CoopSession();
        try {
            host.setGameKind(CoopSession.CoopGameKind.PVP_DUEL);
            assertTrue(host.startHosting(47595, "HostAlpha"));
            int port = host.getBoundPort();
            assertTrue(port > 0);

            String localRoomCode = PvpRoomCode.encode("127.0.0.1", port);
            PvpRoomCode.DecodedEndpoint ep = PvpRoomCode.decode(localRoomCode);
            assertEquals("127.0.0.1", ep.hostIp());
            assertEquals(port, ep.port());

            CountDownLatch peerConnectedLatch = new CountDownLatch(2);
            CountDownLatch setupStartedLatch = new CountDownLatch(2);
            CountDownLatch battleStartedLatch = new CountDownLatch(2);
            CountDownLatch rematchStartedLatch = new CountDownLatch(2);

            CoopSession.CoopListener hostListener = new CoopSession.CoopListener() {
                @Override public void onStateChanged() {
                    if (host.isPeerConnected() && peerConnectedLatch.getCount() > 0) {
                        // Track via check below as well
                    }
                }
                @Override public void onPvpSetupStarted() { setupStartedLatch.countDown(); }
                @Override public void onPvpBattleStarted(int firstTurnPlayer) { battleStartedLatch.countDown(); }
                @Override public void onPvpRematchStarted() { rematchStartedLatch.countDown(); }
            };
            CoopSession.CoopListener clientListener = new CoopSession.CoopListener() {
                @Override public void onPvpSetupStarted() { setupStartedLatch.countDown(); }
                @Override public void onPvpBattleStarted(int firstTurnPlayer) { battleStartedLatch.countDown(); }
                @Override public void onPvpRematchStarted() { rematchStartedLatch.countDown(); }
            };
            host.addListener(hostListener);
            client.addListener(clientListener);

            client.prepareLanClientMode(CoopSession.CoopGameKind.PVP_DUEL);
            client.connectByCodeOrAddress(localRoomCode, CoopSession.DEFAULT_PORT, "ClientBravo");

            long deadline = System.currentTimeMillis() + 5000L;
            while (System.currentTimeMillis() < deadline
                    && (!host.isPeerConnected() || !client.isPeerConnected())) {
                Thread.sleep(30);
            }
            assertTrue(host.isPeerConnected(), "Host should see connected peer");
            assertTrue(client.isPeerConnected(), "Client should see connected host");
            assertTrue(host.canLaunchPvpSetup());

            // 1. Host starts PvP -> both enter SETUP
            assertTrue(host.startPvpSetupAsHost());
            assertTrue(setupStartedLatch.await(5, TimeUnit.SECONDS), "Both sides should enter PvP Setup");
            assertEquals(CoopSession.PvpPhase.SETUP, host.getPvpPhase());
            assertEquals(CoopSession.PvpPhase.SETUP, client.getPvpPhase());

            // 2. Client clicks Ready first, then Host clicks Ready -> both enter BATTLE
            List<Ship> clientFleet = sampleFleet(1);
            List<Ship> hostFleet = sampleFleet(0);
            client.setPvpLocalSetupReady(true, clientFleet);

            deadline = System.currentTimeMillis() + 3000L;
            while (System.currentTimeMillis() < deadline && !host.isPvpOpponentReady()) {
                Thread.sleep(20);
            }
            assertTrue(host.isPvpOpponentReady(), "Host should observe client ready");
            assertEquals(CoopSession.PvpPhase.SETUP, host.getPvpPhase(), "Must wait until both players are ready");

            host.setPvpLocalSetupReady(true, hostFleet);
            assertTrue(battleStartedLatch.await(5, TimeUnit.SECONDS), "Both players should start battle once both ready");
            assertEquals(CoopSession.PvpPhase.BATTLE, host.getPvpPhase());
            assertEquals(CoopSession.PvpPhase.BATTLE, client.getPvpPhase());

            // 3. Verify authoritative host boards match both fleets and resolve shots cleanly
            Board p1Board = host.buildHostPvpBoard(1);
            Board p2Board = host.buildHostPvpBoard(2);
            assertTrue(p1Board.allShipsPlaced());
            assertTrue(p2Board.allShipsPlaced());
            assertEquals(ShotResult.HIT, p2Board.fire(1, 0));
            assertEquals(ShotResult.MISS, p2Board.fire(0, 0));

            // 4. End battle -> mutual rematch vote returns both to SETUP
            host.markPvpEnded();
            assertEquals(CoopSession.PvpPhase.ENDED, host.getPvpPhase());

            client.votePvpRematch();
            deadline = System.currentTimeMillis() + 3000L;
            while (System.currentTimeMillis() < deadline && !host.isPvpOpponentRematchVoted()) {
                Thread.sleep(20);
            }
            assertTrue(host.isPvpOpponentRematchVoted());
            assertEquals(CoopSession.PvpPhase.ENDED, host.getPvpPhase(), "Must wait for both rematch votes");

            host.votePvpRematch();
            assertTrue(rematchStartedLatch.await(5, TimeUnit.SECONDS), "Both should return to Setup on rematch");
            assertEquals(CoopSession.PvpPhase.SETUP, host.getPvpPhase());
            assertEquals(CoopSession.PvpPhase.SETUP, client.getPvpPhase());
            assertFalse(host.isPvpLocalReady());
            assertFalse(host.isPvpOpponentReady());
        } finally {
            client.closeNetworkOnly();
            host.closeNetworkOnly();
        }
    }

    @Test
    void pvpGamePanelBoardsAreCompletelyBlankAndResolveVictoryOverTcp() throws Exception {
        CoopSession host = new CoopSession();
        CoopSession client = new CoopSession();
        AtomicReference<GamePanel> hostPanelRef = new AtomicReference<>();
        AtomicReference<GamePanel> clientPanelRef = new AtomicReference<>();
        try {
            host.setGameKind(CoopSession.CoopGameKind.PVP_DUEL);
            assertTrue(host.startHosting(47597, "HostOne"));
            int port = host.getBoundPort();
            String code = PvpRoomCode.encode("127.0.0.1", port);

            CountDownLatch setupLatch = new CountDownLatch(2);
            CountDownLatch battleLatch = new CountDownLatch(2);
            host.addListener(new CoopSession.CoopListener() {
                @Override public void onPvpSetupStarted() { setupLatch.countDown(); }
                @Override public void onPvpBattleStarted(int firstTurnPlayer) { battleLatch.countDown(); }
            });
            client.addListener(new CoopSession.CoopListener() {
                @Override public void onPvpSetupStarted() { setupLatch.countDown(); }
                @Override public void onPvpBattleStarted(int firstTurnPlayer) { battleLatch.countDown(); }
            });

            client.prepareLanClientMode(CoopSession.CoopGameKind.PVP_DUEL);
            client.connectByCodeOrAddress(code, CoopSession.DEFAULT_PORT, "ClientTwo");

            long deadline = System.currentTimeMillis() + 5000L;
            while (System.currentTimeMillis() < deadline
                    && (!host.isPeerConnected() || !client.isPeerConnected())) {
                Thread.sleep(25);
            }
            assertTrue(host.canLaunchPvpSetup());
            assertTrue(host.startPvpSetupAsHost());
            assertTrue(setupLatch.await(5, TimeUnit.SECONDS));

            List<Ship> hostFleet = sampleFleet(0);
            List<Ship> clientFleet = sampleFleet(1);
            client.setPvpLocalSetupReady(true, clientFleet);
            deadline = System.currentTimeMillis() + 3000L;
            while (System.currentTimeMillis() < deadline && !host.isPvpOpponentReady()) {
                Thread.sleep(20);
            }
            host.setPvpLocalSetupReady(true, hostFleet);
            assertTrue(battleLatch.await(5, TimeUnit.SECONDS));

            SwingUtilities.invokeAndWait(() -> {
                CoopLobbyPanel lobby = new CoopLobbyPanel(() -> {}, (s, f) -> {});
                SetupPanel setup = new SetupPanel(b -> {});
                setup.setPendingPvpSession(host, () -> {}, () -> {});
                assertNotNull(lobby);
                assertNotNull(setup);
                setup.detachPvpListener();

                GamePanel hp = GamePanel.createPvpBattle(host, host.getPvpFirstTurnPlayer(), () -> {}, () -> {});
                GamePanel cp = GamePanel.createPvpBattle(client, client.getPvpFirstTurnPlayer(), () -> {}, () -> {});
                hostPanelRef.set(hp);
                clientPanelRef.set(cp);
            });

            Field pField = GamePanel.class.getDeclaredField("playerBoardPanel");
            Field cField = GamePanel.class.getDeclaredField("computerBoardPanel");
            Field modalField = GamePanel.class.getDeclaredField("raidModalPanel");
            pField.setAccessible(true);
            cField.setAccessible(true);
            modalField.setAccessible(true);

            for (GamePanel gp : new GamePanel[] { hostPanelRef.get(), clientPanelRef.get() }) {
                BoardPanel myBp = (BoardPanel) pField.get(gp);
                BoardPanel oppBp = (BoardPanel) cField.get(gp);
                assertFalse(myBp.isShowShips(), "PvP own grid must hide ships for symmetric blank grid");
                assertFalse(oppBp.isShowShips(), "PvP opponent grid must hide ships");
                for (int r = 0; r < Board.SIZE; r++) {
                    for (int c = 0; c < Board.SIZE; c++) {
                        assertEquals(CellState.EMPTY, myBp.getCellState(r, c));
                        assertEquals(CellState.EMPTY, oppBp.getCellState(r, c));
                    }
                }
            }

            // Collect all 17 coordinates of ClientTwo's fleet and sink them via alternating Host/Client turns over live TCP
            List<int[]> clientTargets = new ArrayList<>();
            for (Ship s : clientFleet) {
                for (int i = 0; i < s.type.length; i++) {
                    int r = s.row + (s.horizontal ? 0 : i);
                    int c = s.col + (s.horizontal ? i : 0);
                    clientTargets.add(new int[] { r, c });
                }
            }
            Method fireAtMethod = GamePanel.class.getDeclaredMethod("fireAt", int.class, int.class);
            fireAtMethod.setAccessible(true);
            Field turnField = GamePanel.class.getDeclaredField("pvpTurnPlayer");
            turnField.setAccessible(true);

            int missRow = 0;
            int missCol = 5;
            for (int[] target : clientTargets) {
                long waitP1 = System.currentTimeMillis() + 3000L;
                while (System.currentTimeMillis() < waitP1 && ((int) turnField.get(hostPanelRef.get())) != 1) {
                    Thread.sleep(10);
                }
                assertEquals(1, (int) turnField.get(hostPanelRef.get()), "Expected Host turn");
                SwingUtilities.invokeAndWait(() -> {
                    try {
                        fireAtMethod.invoke(hostPanelRef.get(), target[0], target[1]);
                    } catch (Exception ex) {
                        throw new RuntimeException(ex);
                    }
                });
                if (host.getPvpPhase() == CoopSession.PvpPhase.ENDED) {
                    break;
                }

                long waitP2 = System.currentTimeMillis() + 3000L;
                while (System.currentTimeMillis() < waitP2 && ((int) turnField.get(clientPanelRef.get())) != 2) {
                    Thread.sleep(10);
                }
                assertEquals(2, (int) turnField.get(clientPanelRef.get()), "Expected Client turn");
                int dr = missRow;
                int dc = missCol++;
                if (missCol >= Board.SIZE) {
                    missCol = 5;
                    missRow++;
                }
                SwingUtilities.invokeAndWait(() -> {
                    try {
                        fireAtMethod.invoke(clientPanelRef.get(), dr, dc);
                    } catch (Exception ex) {
                        throw new RuntimeException(ex);
                    }
                });
            }

            // Wait for PVP_GAME_OVER to reach client
            deadline = System.currentTimeMillis() + 3000L;
            while (System.currentTimeMillis() < deadline
                    && client.getPvpPhase() != CoopSession.PvpPhase.ENDED) {
                Thread.sleep(25);
            }
            assertEquals(CoopSession.PvpPhase.ENDED, host.getPvpPhase());
            assertEquals(CoopSession.PvpPhase.ENDED, client.getPvpPhase());

            SwingUtilities.invokeAndWait(() -> {
                try {
                    javax.swing.JComponent hostModal = (javax.swing.JComponent) modalField.get(hostPanelRef.get());
                    javax.swing.JComponent clientModal = (javax.swing.JComponent) modalField.get(clientPanelRef.get());
                    assertTrue(hostModal.isVisible(), "Host end-of-match modal must be visible");
                    assertTrue(clientModal.isVisible(), "Client end-of-match modal must be visible");
                } catch (Exception ex) {
                    throw new RuntimeException(ex);
                }
            });
        } finally {
            try {
                SwingUtilities.invokeAndWait(() -> {
                    if (hostPanelRef.get() != null) hostPanelRef.get().removeNotify();
                    if (clientPanelRef.get() != null) clientPanelRef.get().removeNotify();
                });
            } catch (Exception ignored) { }
            client.closeNetworkOnly();
            host.closeNetworkOnly();
        }
    }
}
