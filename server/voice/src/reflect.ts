// @peculiar/x509 uses tsyringe, which throws at import time without a Reflect metadata polyfill. ES modules
// run in import order, so apple.ts imports this file before @peculiar/x509.
import "reflect-metadata";
