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

export type Diagram = {
    diagramType: string;
    scanId: string;
    mermaid: string;
};

async function request<T>(url: string, init?: RequestInit): Promise<T> {
    const response = await fetch(url, init);

    if (!response.ok) {
        throw new Error(await response.text());
    }

    return response.json() as Promise<T>;
}

export const getProjects = () =>
    request<Project[]>("/api/projects");

export const createProject = (name: string, description: string) =>
    request<Project>("/api/projects", {
        method: "POST",
        headers: {"Content-Type": "application/json"},
        body: JSON.stringify({name, description}),
    });

export const getScans = (projectId: string) =>
    request<Scan[]>(`/api/projects/${projectId}/scans`);

export async function uploadZip(projectId: string, file: File) {
    const form = new FormData();
    form.append("file", file);

    return request<{ scanId: string; status: string }>(
        `/api/projects/${projectId}/scans`,
        {method: "POST", body: form},
    );
}

export const getArchitectureDiagram = (projectId: string, scanId: string) =>
    request<Diagram>(
        `/api/projects/${projectId}/scans/${scanId}/diagrams/architecture`,
    );
