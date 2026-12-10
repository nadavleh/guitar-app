// Minimal Node typings for `tsc -p tsconfig.test.json` (CI type-checks test/ too, so a
// duplicate declaration or bad import in a verify area fails before it runs). There is no
// @types/node: package-lock can't be regenerated without local Node. Extend as tests need.
declare const process: { argv: string[]; exit(code?: number): never };
declare module "node:fs" {
  export function readFileSync(path: string | URL, encoding: string): string;
}
