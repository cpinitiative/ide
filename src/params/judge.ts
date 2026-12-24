export const match = (param: string): param is 'usaco' | 'cses' =>
	param === 'usaco' || param === 'cses';
