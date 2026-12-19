import {useEffect, useRef, useState} from "react";
import dagre from "@dagrejs/dagre";
import "@xyflow/react/dist/style.css";

import {
    Background,
    Controls,
    ReactFlow,
    useReactFlow,
    EdgeLabelRenderer,
    getSmoothStepPath,
    type Edge,
    type EdgeProps,
    type Node,
} from "@xyflow/react";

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

type GraphState = {
    nodes: Node<GraphNodeData>[];
    edges: Edge[];
};

const edgeTypes = {
    "labeled-arrow": LabeledArrowEdge,
};

const NODE_WIDTH = 220;
const NODE_HEIGHT = 64;

async function getGraph(url: string): Promise<GraphResponse> {
    const response = await fetch(url);

    if (!response.ok) {
        throw new Error(await response.text());
    }

    return (await response.json()) as GraphResponse;
}

function LabeledArrowEdge({
                              id,
                              sourceX,
                              sourceY,
                              targetX,
                              targetY,
                              sourcePosition,
                              targetPosition,
                              data,
                              markerEnd,
                          }: EdgeProps) {
    const offset = typeof data?.offset === "number" ? data.offset : 0;

    const [path, labelX, labelY] = getSmoothStepPath({
        sourceX,
        sourceY,
        targetX,
        targetY,
        sourcePosition,
        targetPosition,
        borderRadius: 12,
        offset,
    });

    return (
        <>
            <path
                id={id}
                d={path}
                fill="none"
                stroke="#64748b"
                strokeWidth={2}
                markerEnd={markerEnd}
            />

            <EdgeLabelRenderer>
                <div
                    style={{
                        position: "absolute",
                        transform: `translate(-50%, -50%) translate(${labelX}px, ${labelY}px)`,
                        pointerEvents: "none",
                        background: "white",
                        border: "1px solid #cbd5e1",
                        borderRadius: 4,
                        padding: "4px 8px",
                        color: "#334155",
                        fontSize: 11,
                        fontWeight: 600,
                        whiteSpace: "nowrap",
                    }}
                >
                    {String(data?.label ?? "")}
                </div>
            </EdgeLabelRenderer>
        </>
    );
}

function toFlowNode(
    node: GraphResponse["nodes"][number],
): Node<GraphNodeData> {
    return {
        id: node.id,
        className: `graph-node graph-node-${node.kind.toLowerCase()}`,
        position: {x: 0, y: 0},
        data: {
            label: node.label,
            kind: node.kind,
            expanded: node.expanded,
        },
    };
}

function toFlowEdge(edge: GraphResponse["edges"][number]): Edge {
    return {
        id: edge.id,
        source: edge.source,
        target: edge.target,
        type: "smoothstep",
        label: edge.label,
        labelShowBg: true,
        labelBgPadding: [8, 4],
        labelBgBorderRadius: 4,
        labelBgStyle: {
            fill: "#ffffff",
            fillOpacity: 1,
        },
        markerEnd: {
            type: "arrowclosed",
            width: 18,
            height: 18,
            color: "#64748b",
        },
    };
}

function separateParallelEdges(edges: Edge[]): Edge[] {
    const counts = new Map<string, number>();
    const indexes = new Map<string, number>();

    for (const edge of edges) {
        const pair = `${edge.source}\u0000${edge.target}`;
        counts.set(pair, (counts.get(pair) ?? 0) + 1);
    }

    return edges.map((edge) => {
        const pair = `${edge.source}\u0000${edge.target}`;
        const count = counts.get(pair) ?? 1;

        if (count <= 1) {
            return edge;
        }

        const index = indexes.get(pair) ?? 0;
        indexes.set(pair, index + 1);

        const offset = (index - (count - 1) / 2) * 26;

        return {
            ...edge,
            data: {
                ...edge.data,
                offset,
            },
        };
    });
}

/**
 * Dagre needs a unique edge name for parallel edges. This prevents multiple
 * edges sharing the same node pair from being collapsed into one route.
 */
function layoutGraph(
    nodes: Node<GraphNodeData>[],
    edges: Edge[],
): GraphState {
    const graph = new dagre.graphlib.Graph();

    graph.setDefaultEdgeLabel(() => ({}));
    graph.setGraph({
        rankdir: "LR",
        align: "UL",
        nodesep: 100,
        ranksep: 180,
        edgesep: 80,
        marginx: 40,
        marginy: 40,
    });

    for (const node of nodes) {
        graph.setNode(node.id, {
            width: NODE_WIDTH,
            height: NODE_HEIGHT,
        });
    }

    for (const edge of edges) {
        graph.setEdge(edge.source, edge.target);
    }

    dagre.layout(graph);

    const positionedNodes = nodes.map((node) => {
        const position = graph.node(node.id);

        return {
            ...node,
            position: {
                x: position.x - NODE_WIDTH / 2,
                y: position.y - NODE_HEIGHT / 2,
            },
        };
    });

    return {
        nodes: positionedNodes,
        edges: separateParallelEdges(edges),
    };
}

function FitGraph({
                      nodeCount,
                      edgeCount,
                  }: {
    nodeCount: number;
    edgeCount: number;
}) {
    const {fitView} = useReactFlow();

    useEffect(() => {
        if (nodeCount > 0) {
            void fitView({duration: 250, padding: 0.2});
        }
    }, [nodeCount, edgeCount, fitView]);

    return null;
}

export default function ArchitectureGraph({
                                              projectId,
                                              scanId,
                                          }: {
    projectId: string;
    scanId: string;
}) {
    const [graphState, setGraphState] = useState<GraphState>({
        nodes: [],
        edges: [],
    });
    const [error, setError] = useState("");
    const expandedIds = useRef(new Set<string>());

    const baseUrl =
        `/api/projects/${encodeURIComponent(projectId)}` +
        `/scans/${encodeURIComponent(scanId)}/graph`;

    useEffect(() => {
        let cancelled = false;

        async function loadInitialGraph() {
            try {
                setError("");
                expandedIds.current.clear();

                const result = await getGraph(baseUrl);

                if (cancelled) return;

                setGraphState(
                    layoutGraph(
                        result.nodes.map(toFlowNode),
                        result.edges.map(toFlowEdge),
                    ),
                );
            } catch (e) {
                if (!cancelled) {
                    setError(
                        e instanceof Error
                            ? e.message
                            : "Could not load graph",
                    );
                }
            }
        }

        void loadInitialGraph();

        return () => {
            cancelled = true;
        };
    }, [baseUrl]);

    async function expandNode(node: Node<GraphNodeData>) {
        if (expandedIds.current.has(node.id)) return;

        if (
            node.data.kind !== "PACKAGE" &&
            node.data.kind !== "TYPE" &&
            node.data.kind !== "METHOD"
        ) {
            return;
        }

        expandedIds.current.add(node.id);
        setError("");

        try {
            const url =
                `${baseUrl}/nodes/${encodeURIComponent(node.data.kind)}` +
                `/${encodeURIComponent(node.id)}/children`;

            const result = await getGraph(url);

            setGraphState((current) => {
                const knownNodeIds = new Set(
                    current.nodes.map((item) => item.id),
                );

                const addedNodes = result.nodes
                    .filter((child) => !knownNodeIds.has(child.id))
                    .map(toFlowNode);

                const mergedNodes = current.nodes
                    .map((item) =>
                        item.id === node.id
                            ? {
                                ...item,
                                data: {
                                    ...item.data,
                                    expanded: true,
                                },
                            }
                            : item,
                    )
                    .concat(addedNodes);

                const knownEdgeIds = new Set(
                    current.edges.map((edge) => edge.id),
                );

                const addedEdges = result.edges
                    .filter((edge) => !knownEdgeIds.has(edge.id))
                    .map(toFlowEdge);

                const mergedEdges = [
                    ...current.edges,
                    ...addedEdges,
                ];

                return layoutGraph(mergedNodes, mergedEdges);
            });
        } catch (e) {
            expandedIds.current.delete(node.id);
            setError(
                e instanceof Error
                    ? e.message
                    : "Could not expand node",
            );
        }
    }

    return (
        <section>
            {error && <p role="alert">{error}</p>}

            <div style={{height: "70vh", border: "1px solid #d8dee8"}}>
                <ReactFlow
                    nodes={graphState.nodes}
                    edges={graphState.edges}
                    onNodeClick={(_, node) => {
                        void expandNode(node);
                    }}
                    fitView
                >
                    <Background/>
                    <Controls/>
                    <FitGraph
                        nodeCount={graphState.nodes.length}
                        edgeCount={graphState.edges.length}
                    />
                </ReactFlow>
            </div>

            <p>Click a package or type box to expand it.</p>
        </section>
    );
}