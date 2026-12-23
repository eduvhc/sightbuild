package com.sightbuild.core;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonPrimitive;
import com.google.gson.TypeAdapter;
import com.google.gson.TypeAdapterFactory;
import com.google.gson.reflect.TypeToken;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonWriter;

import java.io.IOException;
import java.lang.reflect.Field;

/**
 * Reads a {@link BuildPlan.BuildOp} written either as a compact array ({@code ["box","B",0,0,0,4,0,4]}, see
 * {@link Primitive}) or as the older named object. Ops that cannot be read become null and are skipped by the
 * compiler, so one malformed op never discards the rest of a plan.
 */
final class BuildOpJson implements TypeAdapterFactory {
	@Override
	@SuppressWarnings("unchecked")
	public <T> TypeAdapter<T> create(Gson gson, TypeToken<T> type) {
		if (type.getRawType() != BuildPlan.BuildOp.class) return null;
		TypeAdapter<BuildPlan.BuildOp> named = gson.getDelegateAdapter(this, TypeToken.get(BuildPlan.BuildOp.class));
		TypeAdapter<JsonElement> elements = gson.getAdapter(JsonElement.class);
		return (TypeAdapter<T>) new TypeAdapter<BuildPlan.BuildOp>() {
			@Override
			public void write(JsonWriter out, BuildPlan.BuildOp op) throws IOException {
				named.write(out, op);
			}

			@Override
			public BuildPlan.BuildOp read(JsonReader in) throws IOException {
				JsonElement element = elements.read(in);
				try {
					if (element.isJsonArray()) return fromArray(element.getAsJsonArray(), named);
					if (element.isJsonObject()) return named.fromJsonTree(element);
				} catch (RuntimeException ignored) {
					// a malformed op is dropped; the rest of the plan still compiles
				}
				return null;
			}
		};
	}

	static BuildPlan.BuildOp fromArray(JsonArray array, TypeAdapter<BuildPlan.BuildOp> named) {
		if (array.size() < 2 || !isString(array.get(0))) return null;
		Primitive primitive = Primitive.named(array.get(0).getAsString());
		if (primitive == null) return null;
		int last = array.size() - 1;
		BuildPlan.BuildOp op = array.get(last).isJsonObject() ? named.fromJsonTree(array.get(last)) : new BuildPlan.BuildOp();
		if (array.get(last).isJsonObject()) last--;
		op.type = primitive.id;
		if (isString(array.get(1))) op.block = array.get(1).getAsString();
		for (int i = 2; i <= last && i - 2 < primitive.args.size(); i++) {
			assign(op, primitive.args.get(i - 2), array.get(i));
		}
		return op;
	}

	private static void assign(BuildPlan.BuildOp op, String fieldName, JsonElement value) {
		if (!value.isJsonPrimitive()) return;
		JsonPrimitive p = value.getAsJsonPrimitive();
		try {
			Field field = BuildPlan.BuildOp.class.getField(fieldName);
			Class<?> kind = field.getType();
			if (kind == int.class && p.isNumber()) field.setInt(op, (int) Math.round(p.getAsDouble()));
			else if (kind == String.class && p.isString()) field.set(op, p.getAsString());
			else if ((kind == boolean.class || kind == Boolean.class) && p.isBoolean()) field.set(op, p.getAsBoolean());
		} catch (ReflectiveOperationException e) {
			throw new IllegalStateException("Primitive arg names a missing BuildOp field: " + fieldName, e);
		}
	}

	private static boolean isString(JsonElement e) {
		return e.isJsonPrimitive() && e.getAsJsonPrimitive().isString();
	}
}
