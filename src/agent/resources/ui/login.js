const form = document.getElementById("login-form");
const errorBox = document.getElementById("login-error");
const usernameInput = document.getElementById("login-username");
const passwordInput = document.getElementById("login-password");
const submitButton = document.getElementById("login-submit");
const versionMeta = document.querySelector('meta[name="primebackup-version"]')?.content || "";
const versionChannel = document.getElementById("login-version-channel");
if (versionChannel && versionMeta) {
	const lower = versionMeta.toLowerCase();
	const channel = lower.includes("alpha") || lower.includes("阿尔法")
		? "ALPHA 测试版"
		: lower.includes("beta") || lower.includes("β")
			? "BETA 测试版"
			: "稳定版";
	versionChannel.textContent = `v${versionMeta} · ${channel}`;
	versionChannel.classList.toggle("alpha", channel.startsWith("ALPHA"));
	versionChannel.classList.toggle("beta", channel.startsWith("BETA"));
}

function setFormEnabled(enabled) {
	usernameInput.disabled = !enabled;
	passwordInput.disabled = !enabled;
	submitButton.disabled = !enabled;
}

fetch("/api/v1/auth/status")
	.then((response) => response.json())
	.then((status) => {
		if (status.authenticated) {
			location.replace("/");
			return;
		}
		if (!status.remoteLoginEnabled) {
			setFormEnabled(false);
			errorBox.textContent = "外部用户登录未开放。请从服务器本机访问，或通过 SSH 隧道进入。";
			errorBox.classList.remove("hidden");
		} else if (!status.configured) {
			setFormEnabled(false);
			errorBox.textContent = "尚未创建可登录用户，请先在服务器本机管理后台添加账号。";
			errorBox.classList.remove("hidden");
		}
	})
	.catch(() => {});

form.addEventListener("submit", async (event) => {
	event.preventDefault();
	errorBox.classList.add("hidden");
	const payload = {
		username: usernameInput.value.trim(),
		password: passwordInput.value,
	};
	try {
		const response = await fetch("/api/v1/auth/login", {
			method: "POST",
			headers: { "Content-Type": "application/json" },
			body: JSON.stringify(payload),
		});
		const result = await response.json();
		if (!response.ok) {
			throw new Error(result.message || result.error || "登录失败");
		}
		location.replace("/");
	} catch (error) {
		errorBox.textContent = error.message || "登录失败";
		errorBox.classList.remove("hidden");
	}
});
