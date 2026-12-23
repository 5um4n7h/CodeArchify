import {authFetch} from "./auth";

export type Project = {
    projectId: string;
    name: string;
    description: string;
    createdAt: string;
};

export type AuthResponse = {
    userId: string;
    username: string;
    token: string;
};

export async function signupOrLogin(username: string, password: string): Promise<AuthResponse> {
    const response = await authFetch("/api/auth/signup-login", {
        method: "POST",
        headers: {"Content-Type": "application/json"},
        body: JSON.stringify({username, password}),
    });
    if (!response.ok) {
        throw new Error(await responseMessage(response));
    }
    return response.json() as Promise<AuthResponse>;
}

async function responseMessage(response: Response): Promise<string> {
    const text = await response.text();
    if (!text) return `Request failed (${response.status})`;
    try {
        const body = JSON.parse(text) as {detail?: string; message?: string; error?: string};
        return body.detail ?? body.message ?? body.error ?? text;
    } catch {
        return text;
    }
}

export function subscribeToScanProgress(
    url: string,
    onProgress: (progress: {
        scanId: string;
        status: string;
        parsedFiles: number;
        totalFiles: number;
        percentage: number;
        errorMessage: string | null;
    }) => void,
    onError: (error?: unknown) => void,
): () => void {
    const controller = new AbortController();
    console.info("[CodeArchify scan] Connecting to progress stream", {url});

    void (async () => {
        const response = await authFetch(url, {
            headers: {Accept: "text/event-stream"},
            signal: controller.signal,
        });
        if (!response.ok || !response.body) {
            throw new Error(`Could not connect to scan progress stream (HTTP ${response.status})`);
        }
        console.info("[CodeArchify scan] Progress stream connected", {status: response.status});

        const reader = response.body.getReader();
        const decoder = new TextDecoder();
        let buffer = "";

        while (!controller.signal.aborted) {
            const {value, done} = await reader.read();
            if (done) break;

            buffer += decoder.decode(value, {stream: true}).replaceAll("\r\n", "\n");
            const events = buffer.split("\n\n");
            buffer = events.pop() ?? "";

            for (const eventText of events) {
                const eventName = eventText.match(/^event:\s*(.+)$/m)?.[1];
                const data = eventText
                    .split("\n")
                    .filter((line) => line.startsWith("data:"))
                    .map((line) => line.slice(5).trimStart())
                    .join("\n");
                if (eventName === "progress" && data) {
                    try {
                        onProgress(JSON.parse(data));
                    } catch (error) {
                        console.error("[CodeArchify scan] Could not decode progress event", error);
                        throw error;
                    }
                }
            }
        }
        if (!controller.signal.aborted) {
            const error = new Error("Scan progress stream closed before cancellation");
            console.warn("[CodeArchify scan] Progress stream closed unexpectedly", error);
            onError(error);
        }
    })().catch((error: unknown) => {
        if (!controller.signal.aborted) {
            console.error("[CodeArchify scan] Progress stream failed", error);
            onError(error);
        }
    });

    return () => {
        console.info("[CodeArchify scan] Closing progress stream");
        controller.abort();
    };
}

export type Scan = {
    scanId: string;
    name: string;
    status: string;
    startedAt: string | null;
    completedAt: string | null;
    parsedFileCount: number | null;
    errorMessage: string | null;
};

export async function renameProject(
    projectId: string,
    name: string,
): Promise<Project> {
    const response = await authFetch(
        `/api/projects/${encodeURIComponent(projectId)}`,
        {
            method: "PATCH",
            headers: {"Content-Type": "application/json"},
            body: JSON.stringify({name}),
        },
    );

    if (!response.ok) {
        throw new Error(await response.text());
    }

    return response.json();
}

export async function deleteProject(projectId: string): Promise<void> {
    const response = await authFetch(
        `/api/projects/${encodeURIComponent(projectId)}`,
        {method: "DELETE"},
    );

    if (!response.ok) {
        throw new Error(await response.text());
    }
}

export async function renameScan(
    projectId: string,
    scanId: string,
    name: string,
): Promise<Scan> {
    const response = await authFetch(
        `/api/projects/${encodeURIComponent(projectId)}` +
        `/scans/${encodeURIComponent(scanId)}`,
        {
            method: "PATCH",
            headers: {"Content-Type": "application/json"},
            body: JSON.stringify({name}),
        },
    );

    if (!response.ok) {
        throw new Error(await response.text());
    }

    return response.json();
}

export async function deleteScan(
    projectId: string,
    scanId: string,
): Promise<void> {
    const response = await authFetch(
        `/api/projects/${encodeURIComponent(projectId)}` +
        `/scans/${encodeURIComponent(scanId)}`,
        {method: "DELETE"},
    );

    if (!response.ok) {
        throw new Error(await response.text());
    }
}
