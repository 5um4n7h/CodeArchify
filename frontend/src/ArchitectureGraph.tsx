import {useEffect, useRef, useState} from "react";
import {
    Background,
    Controls,
    ReactFlow,
    type Edge,
    type Node,
} from "@xyflow/react";
import "@xyflow/react/dist/style.css";

type GraphNodeData = {
    label: string;
    kind: string;
    expanded: boolean;
};

type GraphResponse = {
    nodes: {
        id: string;
        label: string;
        kind: string;
        expanded: boolean;
    }[];
    edges: {
        id: string;
        source: string;
        target: string;
        label: string;
    }[];
};

async function getGraph(url: string): Promise<GraphResponse> {
    const response = await fetch(url);
    if (!response.ok) throw new Error(await response.text());
    return response.json();
}

export default function ArchitectureGraph({
                                              projectId,
                                              scanId,
                                          }: {
    projectId: string;
    scanId: string;
}) {
    const [nodes, setNodes] = useState<Node<GraphNodeData>[]>([]);
    const [edges, setEdges] = useState<Edge[]>([]);
    const [error, setError] = useState("");
    const expandedIds = useRef(new Set<string>());

    const baseUrl =
        `/api/projects/${encodeURIComponent(projectId)}` +
        `/scans/${encodeURIComponent(scanId)}/graph`;

    useEffect(() => {
        let cancelled = false;

        async function load() {
            try {
                setError("");
                expandedIds.current.clear();

                const graph = await getGraph(baseUrl);
                if (cancelled) return;

                setNodes(
                    graph.nodes.map((node, index) => ({
                        id: node.id,
                        className: `graph-node graph-node-${node.kind.toLowerCase()}`,
                        position:
                            node.kind === "PROJECT"
                                ? {x: 40, y: 120}
                                : {x: 340, y: 40 + index * 130},
                        data: {
                            label: node.label,
                            kind: node.kind,
                            expanded: node.expanded,
                        },
                    })),
                );

                setEdges(
                    graph.edges.map((edge) => ({
                        ...edge,
                        type: "smoothstep",
                        label: edge.label,
                    })),
                );
            } catch (e) {
                if (!cancelled) {
                    setError(e instanceof Error ? e.message : "Could not load graph");
                }
            }
        }

        void load();
        return () => {
            cancelled = true;
        };
    }, [baseUrl]);

    async function expandNode(node: Node<GraphNodeData>) {
        if (expandedIds.current.has(node.id)) return;
        if (node.data.kind !== "PACKAGE" && node.data.kind !== "TYPE") return;

        expandedIds.current.add(node.id);
        setError("");

        try {
            const url =
                `${baseUrl}/nodes/${encodeURIComponent(node.data.kind)}` +
                `/${encodeURIComponent(node.id)}/children`;

            const graph = await getGraph(url);

            setNodes((current) => {
                const existingIds = new Set(current.map((item) => item.id));
                const additions = graph.nodes
                    .filter((child) => !existingIds.has(child.id))
                    .map((child, index) => ({
                        id: child.id,
                        className: `graph-node graph-node-${child.kind.toLowerCase()}`,
                        position: {
                            x: node.position.x + 300,
                            y: node.position.y + index * 110,
                        },
                        data: {
                            label: child.label,
                            kind: child.kind,
                            expanded: child.expanded,
                        },
                    }));

                return current.map((item) =>
                    item.id === node.id
                        ? {...item, data: {...item.data, expanded: true}}
                        : item,
                ).concat(additions);
            });

            setEdges((current) => {
                const existingIds = new Set(current.map((edge) => edge.id));
                const additions = graph.edges
                    .filter((edge) => !existingIds.has(edge.id))
                    .map((edge) => ({
                        ...edge,
                        type: "smoothstep" as const,
                        label: edge.label,
                    }));

                return [...current, ...additions];
            });
        } catch (e) {
            expandedIds.current.delete(node.id);
            setError(e instanceof Error ? e.message : "Could not expand node");
        }
    }

    return (
        <section>
            {error && <p role="alert">{error}</p>}

            <div style={{height: "70vh", border: "1px solid #d8dee8"}}>
                <ReactFlow
                    nodes={nodes}
                    edges={edges}
                    onNodeClick={(_, node) => void expandNode(node)}
                    fitView
                >
                    <Background/>
                    <Controls/>
                </ReactFlow>
            </div>

            <p>Click a package or type box to expand it.</p>
        </section>
    );
}