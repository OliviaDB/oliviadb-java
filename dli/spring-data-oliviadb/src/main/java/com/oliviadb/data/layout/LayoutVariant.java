// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.layout;

import java.util.List;

/**
 * A REDEFINES variant of a {@link SegmentLayout}: its fields are present when the
 * discriminator field (by number) has one of the values (as decoded text, sorted).
 */
public record LayoutVariant(int discriminator, List<String> values, List<LayoutField> fields) {}
