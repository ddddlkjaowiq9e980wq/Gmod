package me.nillerusr.gmod;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import java.io.Closeable;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import in.dragonbra.javasteam.enums.EResult;
import in.dragonbra.javasteam.steam.authentication.AuthPollResult;
import in.dragonbra.javasteam.steam.authentication.AuthSessionDetails;
import in.dragonbra.javasteam.steam.authentication.CredentialsAuthSession;
import in.dragonbra.javasteam.steam.authentication.IAuthenticator;
import in.dragonbra.javasteam.steam.handlers.steamapps.License;
import in.dragonbra.javasteam.steam.handlers.steamapps.callback.LicenseListCallback;
import in.dragonbra.javasteam.steam.handlers.steamuser.LogOnDetails;
import in.dragonbra.javasteam.steam.handlers.steamuser.SteamUser;
import in.dragonbra.javasteam.steam.handlers.steamuser.callback.LoggedOffCallback;
import in.dragonbra.javasteam.steam.handlers.steamuser.callback.LoggedOnCallback;
import in.dragonbra.javasteam.steam.steamclient.SteamClient;
import in.dragonbra.javasteam.steam.steamclient.callbackmgr.CallbackManager;
import in.dragonbra.javasteam.steam.steamclient.callbacks.ConnectedCallback;
import in.dragonbra.javasteam.steam.steamclient.callbacks.DisconnectedCallback;
import in.dragonbra.javasteam.steam.steamclient.configuration.SteamConfiguration;
import okhttp3.OkHttpClient;

/**
 * Steam 접속 / 로그인 세션 (프로세스 전체에서 하나).
 *
 * - 아이디 + 비밀번호로 로그인하고 Steam Guard(앱 코드 / 이메일 코드 / 모바일 앱 승인)를 처리한다.
 * - 비밀번호는 저장하지 않는다. 로그인에 성공하면 Steam 이 발급한 refresh token 만 앱 전용
 *   저장소(MODE_PRIVATE)에 보관하고, 다음 실행부터는 그 토큰으로 자동 로그인한다.
 * - 다운로드 서비스(GmodDownloadService)가 같은 SteamClient 를 가져다 쓴다.
 */
public final class SteamSession {
	private static final String TAG = "GmodSteam";

	private static final String PREFS = "gmod_steam";
	private static final String KEY_ACCOUNT = "account";
	private static final String KEY_TOKEN = "refresh_token";

	/** 같은 계정으로 실제 Steam 클라이언트와 동시에 로그인할 수 있게 하는 고유 login id ('GMOD') */
	private static final int LOGIN_ID = 0x474D4F44;

	private static final int MAX_RECONNECT = 5;

	public enum State {
		LOGGED_OUT, CONNECTING, AUTHENTICATING, LOGGED_IN, ERROR
	}

	/** Steam Guard 입력창을 띄우는 UI 쪽 구현 (메인 스레드가 아닌 곳에서 호출될 수 있음) */
	public interface PromptHandler {
		void onDeviceCode(boolean previousCodeWasIncorrect, CompletableFuture<String> result);

		void onEmailCode(String email, boolean previousCodeWasIncorrect, CompletableFuture<String> result);

		/** result 에 true 를 넣으면 모바일 앱에서 승인할 때까지 대기, false 면 코드 입력으로 전환 */
		void onDeviceConfirmation(CompletableFuture<Boolean> result);
	}

	private interface PromptRequest {
		void deliver(PromptHandler handler);

		boolean isDone();

		void cancel();
	}

	private static final SteamSession INSTANCE = new SteamSession();

	public static SteamSession get() {
		return INSTANCE;
	}

	private SteamSession() {
	}

	private SharedPreferences prefs;

	private volatile State state = State.LOGGED_OUT;
	private volatile String message = "";

	private final Object lock = new Object();
	private int generation = 0;

	private SteamClient client;
	private CallbackManager manager;
	private SteamUser steamUser;
	private final List<Closeable> subscriptions = new ArrayList<Closeable>();

	private volatile CompletableFuture<List<License>> licenseFuture = new CompletableFuture<List<License>>();

	// 비밀번호 로그인 진행 중에만 값이 있다. 인증이 끝나면 즉시 null 로 지운다.
	private String pendingUser;
	private String pendingPassword;

	private int reconnectAttempts = 0;

	private final Object promptLock = new Object();
	private PromptHandler promptHandler;
	private PromptRequest pendingPrompt;

	// ---------------------------------------------------------------- public API

	public void init(Context ctx) {
		synchronized (lock) {
			if (prefs == null)
				prefs = ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
		}
	}

	public State getState() {
		return state;
	}

	public String getMessage() {
		return message;
	}

	public boolean hasSavedLogin() {
		return prefs != null && prefs.getString(KEY_TOKEN, null) != null && prefs.getString(KEY_ACCOUNT, null) != null;
	}

	public String getAccountName() {
		return prefs == null ? null : prefs.getString(KEY_ACCOUNT, null);
	}

	public SteamClient getClient() {
		synchronized (lock) {
			return client;
		}
	}

	public void setPromptHandler(PromptHandler handler) {
		PromptRequest req = null;
		synchronized (promptLock) {
			promptHandler = handler;
			if (pendingPrompt != null && pendingPrompt.isDone())
				pendingPrompt = null;
			if (handler != null)
				req = pendingPrompt;
		}
		if (req != null)
			req.deliver(handler);
	}

	/** 아이디 / 비밀번호 로그인 시작. 진행 상황은 getState() / getMessage() 로 확인. */
	public void loginWithPassword(String username, String password) {
		synchronized (lock) {
			stopClientLocked();
			pendingUser = username;
			pendingPassword = password;
			reconnectAttempts = 0;
			startClientLocked();
		}
	}

	/** 저장된 refresh token 으로 자동 로그인 */
	public void loginWithSavedToken() {
		synchronized (lock) {
			if (!hasSavedLogin())
				return;
			stopClientLocked();
			pendingUser = null;
			pendingPassword = null;
			reconnectAttempts = 0;
			startClientLocked();
		}
	}

	/** 로그아웃 + 저장된 토큰 삭제 */
	public void logout() {
		synchronized (lock) {
			stopClientLocked();
			pendingUser = null;
			pendingPassword = null;
			if (prefs != null)
				prefs.edit().remove(KEY_TOKEN).remove(KEY_ACCOUNT).apply();
			setState(State.LOGGED_OUT, "");
		}
	}

	/** 라이선스 목록이 도착할 때까지 대기 (로그인 직후 Steam 이 보내줌) */
	public List<License> awaitLicenses(long timeoutSeconds) throws Exception {
		return licenseFuture.get(timeoutSeconds, TimeUnit.SECONDS);
	}

	// ---------------------------------------------------------------- client lifecycle

	private void startClientLocked() {
		final int gen = ++generation;

		OkHttpClient http = new OkHttpClient.Builder()
			.connectTimeout(15, TimeUnit.SECONDS)
			.readTimeout(60, TimeUnit.SECONDS)
			.writeTimeout(30, TimeUnit.SECONDS)
			.build();

		SteamConfiguration config = SteamConfiguration.create(builder -> {
			builder.withHttpClient(http);
		});

		final SteamClient c = new SteamClient(config);
		final CallbackManager m = new CallbackManager(c);
		final SteamUser u = c.getHandler(SteamUser.class);

		client = c;
		manager = m;
		steamUser = u;
		licenseFuture = new CompletableFuture<List<License>>();

		subscriptions.add(m.subscribe(ConnectedCallback.class, cb -> {
			onConnected(gen);
		}));
		subscriptions.add(m.subscribe(DisconnectedCallback.class, cb -> {
			onDisconnected(gen, cb.isUserInitiated());
		}));
		subscriptions.add(m.subscribe(LoggedOnCallback.class, cb -> {
			onLoggedOn(gen, cb);
		}));
		subscriptions.add(m.subscribe(LoggedOffCallback.class, cb -> {
			onLoggedOff(gen, cb);
		}));
		subscriptions.add(m.subscribe(LicenseListCallback.class, cb -> {
			onLicenseList(gen, cb);
		}));

		setState(State.CONNECTING, "");

		Thread t = new Thread(new Runnable() {
			@Override
			public void run() {
				try {
					c.connect();
				} catch (Exception e) {
					fail(gen, describe(e));
					return;
				}
				while (isCurrent(gen)) {
					try {
						m.runWaitCallbacks(1000L);
					} catch (Exception e) {
						Log.w(TAG, "callback loop: " + e);
					}
				}
			}
		}, "SteamCallbacks");
		t.setDaemon(true);
		t.start();
	}

	private void stopClientLocked() {
		generation++;
		cancelPendingPrompt();

		for (Closeable s : subscriptions) {
			try {
				s.close();
			} catch (IOException ignored) {
			}
		}
		subscriptions.clear();

		final SteamClient old = client;
		client = null;
		manager = null;
		steamUser = null;

		if (old != null) {
			// disconnect 가 네트워크 I/O 를 기다릴 수 있으니 별도 스레드에서
			new Thread(new Runnable() {
				@Override
				public void run() {
					try {
						old.disconnect();
					} catch (Exception ignored) {
					}
				}
			}, "SteamDisconnect").start();
		}
	}

	private boolean isCurrent(int gen) {
		synchronized (lock) {
			return gen == generation;
		}
	}

	private void setState(State s, String msg) {
		message = msg == null ? "" : msg;
		state = s;
	}

	private void fail(int gen, String msg) {
		synchronized (lock) {
			if (gen != generation)
				return;
			pendingPassword = null;
			pendingUser = null;
			setState(State.ERROR, msg);
		}
	}

	// ---------------------------------------------------------------- Steam callbacks

	private void onConnected(final int gen) {
		if (!isCurrent(gen))
			return;

		setState(State.AUTHENTICATING, "");

		// 인증 과정은 사용자 입력을 기다리며 오래 블록되므로 콜백 스레드에서 분리한다.
		Thread t = new Thread(new Runnable() {
			@Override
			public void run() {
				doLogon(gen);
			}
		}, "SteamLogon");
		t.setDaemon(true);
		t.start();
	}

	private void doLogon(int gen) {
		final SteamClient c;
		final SteamUser u;
		final String user;
		final String pass;
		synchronized (lock) {
			if (gen != generation)
				return;
			c = client;
			u = steamUser;
			user = pendingUser;
			pass = pendingPassword;
		}
		if (c == null || u == null)
			return;

		try {
			String accountName;
			String refreshToken;

			if (user != null && pass != null) {
				AuthSessionDetails details = new AuthSessionDetails();
				details.username = user;
				details.password = pass;
				details.deviceFriendlyName = "Garry's Mod (Android)";
				details.persistentSession = true;
				details.authenticator = new PromptAuthenticator();

				CredentialsAuthSession authSession =
					c.getAuthentication().beginAuthSessionViaCredentials(details).get(2, TimeUnit.MINUTES);
				AuthPollResult result = authSession.pollingWaitForResult().get(10, TimeUnit.MINUTES);

				accountName = result.getAccountName();
				refreshToken = result.getRefreshToken();

				synchronized (lock) {
					if (gen != generation)
						return;
					// 비밀번호는 더 이상 필요 없으므로 즉시 폐기
					pendingUser = null;
					pendingPassword = null;
				}
				prefs.edit().putString(KEY_ACCOUNT, accountName).putString(KEY_TOKEN, refreshToken).apply();
			} else {
				accountName = prefs.getString(KEY_ACCOUNT, null);
				refreshToken = prefs.getString(KEY_TOKEN, null);
				if (accountName == null || refreshToken == null)
					throw new IllegalStateException("no saved login");
			}

			if (!isCurrent(gen))
				return;

			LogOnDetails logon = new LogOnDetails();
			logon.setUsername(accountName);
			logon.setAccessToken(refreshToken);
			logon.setShouldRememberPassword(true);
			logon.setLoginID(LOGIN_ID);

			u.logOn(logon);
		} catch (Exception e) {
			fail(gen, describe(e));
		}
	}

	private void onLoggedOn(int gen, LoggedOnCallback cb) {
		if (!isCurrent(gen))
			return;

		EResult r = cb.getResult();
		if (r == EResult.OK) {
			synchronized (lock) {
				reconnectAttempts = 0;
			}
			setState(State.LOGGED_IN, "");
			return;
		}

		// 저장된 토큰이 더 이상 유효하지 않으면 지운다 (다음엔 비밀번호 로그인)
		if (r == EResult.InvalidPassword || r == EResult.AccessDenied
			|| r == EResult.Expired || r == EResult.Revoked) {
			if (prefs != null)
				prefs.edit().remove(KEY_TOKEN).apply();
		}
		fail(gen, "Steam: " + r);
	}

	private void onLoggedOff(int gen, LoggedOffCallback cb) {
		if (!isCurrent(gen))
			return;
		fail(gen, "Steam: " + cb.getResult());
	}

	private void onDisconnected(final int gen, boolean userInitiated) {
		final SteamClient c;
		synchronized (lock) {
			if (gen != generation)
				return;
			c = client;
			if (userInitiated) {
				setState(State.LOGGED_OUT, "");
				return;
			}
			if (state == State.ERROR || c == null)
				return;
			// 비밀번호 인증 도중 끊기면 처음부터 다시 하도록 에러 처리
			if (pendingPassword != null) {
				setState(State.ERROR, "Disconnected from Steam");
				pendingPassword = null;
				pendingUser = null;
				return;
			}
			if (reconnectAttempts >= MAX_RECONNECT) {
				setState(State.ERROR, "Disconnected from Steam");
				return;
			}
			reconnectAttempts++;
			setState(State.CONNECTING, "reconnect");
		}

		Thread t = new Thread(new Runnable() {
			@Override
			public void run() {
				try {
					Thread.sleep(3000L);
				} catch (InterruptedException e) {
					return;
				}
				if (!isCurrent(gen))
					return;
				try {
					c.connect();
				} catch (Exception e) {
					fail(gen, describe(e));
				}
			}
		}, "SteamReconnect");
		t.setDaemon(true);
		t.start();
	}

	private void onLicenseList(int gen, LicenseListCallback cb) {
		if (!isCurrent(gen))
			return;
		if (cb.getResult() == EResult.OK) {
			licenseFuture.complete(cb.getLicenseList());
		} else {
			licenseFuture.completeExceptionally(new IllegalStateException("License list: " + cb.getResult()));
		}
	}

	// ---------------------------------------------------------------- Steam Guard prompts

	private void postPrompt(PromptRequest req) {
		PromptHandler h;
		synchronized (promptLock) {
			pendingPrompt = req;
			h = promptHandler;
		}
		if (h != null)
			req.deliver(h);
	}

	private void cancelPendingPrompt() {
		PromptRequest req;
		synchronized (promptLock) {
			req = pendingPrompt;
			pendingPrompt = null;
		}
		if (req != null)
			req.cancel();
	}

	private final class CodePrompt implements PromptRequest {
		final boolean email;
		final String address;
		final boolean wrong;
		final CompletableFuture<String> future = new CompletableFuture<String>();

		CodePrompt(boolean email, String address, boolean wrong) {
			this.email = email;
			this.address = address;
			this.wrong = wrong;
		}

		@Override
		public void deliver(PromptHandler handler) {
			if (email)
				handler.onEmailCode(address, wrong, future);
			else
				handler.onDeviceCode(wrong, future);
		}

		@Override
		public boolean isDone() {
			return future.isDone();
		}

		@Override
		public void cancel() {
			future.cancel(true);
		}
	}

	private final class ConfirmPrompt implements PromptRequest {
		final CompletableFuture<Boolean> future = new CompletableFuture<Boolean>();

		@Override
		public void deliver(PromptHandler handler) {
			handler.onDeviceConfirmation(future);
		}

		@Override
		public boolean isDone() {
			return future.isDone();
		}

		@Override
		public void cancel() {
			future.cancel(true);
		}
	}

	private final class PromptAuthenticator implements IAuthenticator {
		@Override
		public CompletableFuture<String> getDeviceCode(boolean previousCodeWasIncorrect) {
			CodePrompt p = new CodePrompt(false, null, previousCodeWasIncorrect);
			postPrompt(p);
			return p.future;
		}

		@Override
		public CompletableFuture<String> getEmailCode(String email, boolean previousCodeWasIncorrect) {
			CodePrompt p = new CodePrompt(true, email, previousCodeWasIncorrect);
			postPrompt(p);
			return p.future;
		}

		@Override
		public CompletableFuture<Boolean> acceptDeviceConfirmation() {
			ConfirmPrompt p = new ConfirmPrompt();
			postPrompt(p);
			return p.future;
		}
	}

	// ---------------------------------------------------------------- helpers

	static String describe(Throwable t) {
		while ((t instanceof ExecutionException) && t.getCause() != null)
			t = t.getCause();
		if (t instanceof CancellationException)
			return "Cancelled";
		String m = t.getMessage();
		if (m == null || m.isEmpty())
			return t.getClass().getSimpleName();
		return m;
	}
}
