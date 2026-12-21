export type Project = {
    projectId: string;
    name: string;
    description: string;
    createdAt: string;
};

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
    const response = await fetch(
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
    const response = await fetch(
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
    const response = await fetch(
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
    const response = await fetch(
        `/api/projects/${encodeURIComponent(projectId)}` +
        `/scans/${encodeURIComponent(scanId)}`,
        {method: "DELETE"},
    );

    if (!response.ok) {
        throw new Error(await response.text());
    }
}
