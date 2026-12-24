export const load = ({ params }) => {
	return {
		problemId: params.judge === 'cses' ? `cses-${params.id}` : params.id
	};
};
