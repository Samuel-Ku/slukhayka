import { mkdirSync, readFileSync, writeFileSync } from "node:fs";
import { Resvg } from "@resvg/resvg-js";

const artwork = readFileSync(new URL("./khvoia.svg", import.meta.url));
const output = new URL("../public/icons/", import.meta.url);
mkdirSync(output, { recursive: true });

for (const size of [192, 512]) {
  const icon = new Resvg(artwork, {
    background: "#F4EFE2",
    fitTo: { mode: "width", value: size },
  });
  writeFileSync(new URL(`icon-${size}.png`, output), icon.render().asPng());
}
