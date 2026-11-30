import { detectPage } from "./detect.js";
import { readRevised } from "./read.js";
import { write } from "./write.js";

globalThis.recognize = async (pixels, width, height, metadata, infer, prepareImage, serializeMusic) => {
    function wrap(buffer, dims) {
        return { data: new Float32Array(buffer), dims: dims.split(",").map(Number), buffer };
    }
    function run(graph, inputs) {
        const tensors = {};
        for (const [name, tensor] of Object.entries(inputs)) {
            const { data, dims } = tensor;
            const buffer = tensor.buffer ?? (
                data.byteOffset === 0 && data.byteLength === data.buffer.byteLength
                    ? data.buffer
                    : data.buffer.slice(data.byteOffset, data.byteOffset + data.byteLength)
            );
            tensors[name] = { buffer, dims };
        }
        const result = infer(graph, tensors);
        const output = {};
        // The Kotlin bridge returns alternating name, buffer and shape entries.
        for (let i = 0; i < result.length; i += 3) {
            output[result[i]] = wrap(result[i + 1], result[i + 2]);
        }
        return output;
    }
    const models = {
        trunk: (image) => run("trunk", { image }),
        verifier: (feeds) => run("verifier", feeds),
        evidence: (feeds) => run("evidence", feeds),
    };
    const meta = JSON.parse(metadata);
    const data = new Uint8Array(pixels).slice();
    const { dets } = await detectPage(data, width, height, models, meta, { prepareImage });
    const reading = await readRevised(dets, width, height, models, meta, { gray: { data, width, height } });
    const musicXml = serializeMusic ? write(reading) : "";
    const { mask, page, ...layout } = reading.layout;
    const result = JSON.stringify({ layout, tok: reading.tok, attn: {} }, (key, value) =>
        value instanceof Map ? Object.fromEntries(value) : value,
    );
    return { musicXml, reading: result };
};
