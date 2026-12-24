/**
 * Stands in for Node built-ins that pyright-internal imports but never needs here. They are either
 * used for types only or probed at run time ("if (os.homedir)", "if (crypto.randomBytes)").
 */
export {};
