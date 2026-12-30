package app.grabador

import app.grabador.ui.Perm

typealias Perms = Set<Perm>

/** The permissions given, one flag for each [Perm] in its order. */
fun perms(vararg on: Boolean): Perms = Perm.entries.filterIndexed { i, _ -> on[i] }.toSet()
