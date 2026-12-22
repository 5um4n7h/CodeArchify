const TOKEN_KEY = "codearchify_access_token";
const USERNAME_KEY = "codearchify_username";

function readStorage(key: string): string | null {
    try {
        return localStorage.getItem(key);
    } catch {
        return null;
    }
}

let accessToken: string | null = readStorage(TOKEN_KEY);

export function getStoredUsername(): string | null {
    return accessToken ? readStorage(USERNAME_KEY) : null;
}

export function setAccessToken(token: string, username: string): void {
    accessToken = token;
    try {
        localStorage.setItem(TOKEN_KEY, token);
        localStorage.setItem(USERNAME_KEY, username);
    } catch {
        // Keep the active session in memory if browser storage is unavailable.
    }
}

export function clearAccessToken(): void {
    accessToken = null;
    try {
        localStorage.removeItem(TOKEN_KEY);
        localStorage.removeItem(USERNAME_KEY);
    } catch {
        // The in-memory token is still cleared if browser storage is unavailable.
    }
}

export async function authFetch(
    input: RequestInfo | URL,
    init: RequestInit = {},
): Promise<Response> {
    const hadToken = accessToken !== null;
    const headers = new Headers(init.headers);
    if (accessToken) {
        headers.set("Authorization", `Bearer ${accessToken}`);
    }

    const response = await fetch(input, {...init, headers});
    if (response.status === 401 && hadToken) {
        window.dispatchEvent(new Event("auth-expired"));
    }
    return response;
}
