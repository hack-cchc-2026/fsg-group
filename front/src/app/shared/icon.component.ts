import { ChangeDetectionStrategy, Component, input } from '@angular/core';

/** Icono de línea del sprite `public/icons.svg` (Lucide, trazo 1.5). */
@Component({
  selector: 'app-icon',
  changeDetection: ChangeDetectionStrategy.OnPush,
  host: { 'aria-hidden': 'true' },
  template: `<svg [attr.width]="size()" [attr.height]="size()" viewBox="0 0 24 24" fill="none" stroke="currentColor"
    stroke-width="1.5" stroke-linecap="round" stroke-linejoin="round" focusable="false"><use [attr.href]="'icons.svg#' + name()" /></svg>`,
  styles: `:host { display: inline-grid; place-items: center; flex: none; line-height: 0; } svg { display: block; }`
})
export class Icon {
  name = input.required<string>();
  size = input<number | string>(20);
}
